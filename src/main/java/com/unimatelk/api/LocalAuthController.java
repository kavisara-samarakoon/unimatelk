package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.LocalAccountPrincipal;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationTrustResolver;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

@RestController
@RequestMapping("/api/auth")
public class LocalAuthController {

    private final AppUserRepository userRepo;
    private final PasswordEncoder encoder = new BCryptPasswordEncoder();
    private final SecureRandom random = new SecureRandom();
    private final AuthenticationTrustResolver trustResolver = new AuthenticationTrustResolverImpl();
    private final HttpSessionSecurityContextRepository securityContexts = new HttpSessionSecurityContextRepository();
    // Match SecurityConfig's cookie repository and default XOR request handler.
    private final CsrfAuthenticationStrategy csrfAuthentication =
            new CsrfAuthenticationStrategy(CookieCsrfTokenRepository.withHttpOnlyFalse());

    public LocalAuthController(AppUserRepository userRepo) {
        this.userRepo = userRepo;
    }

    // -------- DTOs --------
    public record SignupReq(
            @NotBlank String name,
            @NotBlank @Email String email,
            @NotBlank @Size(min = 8, max = 72) String password
    ) {}

    public record LoginReq(
            @NotBlank @Email String email,
            @NotBlank String password
    ) {}

    public record ForgotReq(
            @NotBlank @Email String email
    ) {}

    public record ResetReq(
            @NotBlank String token,
            @NotBlank @Size(min = 8, max = 72) String newPassword
    ) {}

    // -------- Helpers --------
    private static String normEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private void requireSignedOut(SecurityContext context) {
        if (trustResolver.isAuthenticated(context.getAuthentication())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Sign out before signing in or creating another account.");
        }
    }

    private void saveUserAndAuthenticate(HttpServletRequest request, HttpServletResponse response, AppUser u) {
        var existingSession = request.getSession(false);
        var session = existingSession != null ? existingSession : request.getSession();
        synchronized (WebUtils.getSessionMutex(session)) {
            // Re-read the session so overlapping local requests cannot replace the first login.
            requireSignedOut(securityContexts.loadDeferredContext(request).get());
            userRepo.save(u);

            // Use the same servlet operation as Spring Security's default fixation strategy.
            if (existingSession != null) {
                request.changeSessionId();
            }
            // Build a principal that looks like an OAuth2User so your existing controllers keep working
            List<GrantedAuthority> auths = List.of(new SimpleGrantedAuthority("ROLE_" + (u.getRole() == null ? "STUDENT" : u.getRole())));

            Map<String, Object> attrs = new HashMap<>();
            attrs.put("email", u.getEmail());
            attrs.put("name", u.getName());
            attrs.put("picture", u.getPictureUrl());

            LocalAccountPrincipal principal = new LocalAccountPrincipal(auths, attrs, u.getId());
            OAuth2AuthenticationToken authentication = new OAuth2AuthenticationToken(principal, auths, "local");

            csrfAuthentication.onAuthentication(authentication, request, response);

            SecurityContext ctx = SecurityContextHolder.createEmptyContext();
            ctx.setAuthentication(authentication);
            securityContexts.saveContext(ctx, request, response);
            SecurityContextHolder.setContext(ctx);
        }
    }

    private String makeToken() {
        byte[] b = new byte[32];
        random.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    // -------- Endpoints --------

    @PostMapping("/signup")
    public Map<String, Object> signup(@Valid @RequestBody SignupReq req,
                                      HttpServletRequest request, HttpServletResponse response) {
        requireSignedOut(SecurityContextHolder.getContext());
        String email = normEmail(req.email());

        Optional<AppUser> existing = userRepo.findByEmail(email);
        if (existing.isPresent()) {
            AppUser u = existing.get();
            // If Google account exists, don't create duplicate
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "This email is already registered. Please Sign In (Google or Reset Password).");
        }

        AppUser u = new AppUser();
        u.setEmail(email);
        u.setName(req.name().trim());
        u.setPictureUrl(null);
        u.setRole("STUDENT");
        u.setStatus("ACTIVE");
        u.setCreatedAt(Instant.now());
        u.setLastActiveAt(Instant.now());

        u.setAuthProvider("LOCAL");
        u.setPasswordHash(encoder.encode(req.password()));

        // ✅ auto-login after signup
        saveUserAndAuthenticate(request, response, u);

        return Map.of("ok", true);
    }

    @PostMapping("/login")
    public Map<String, Object> login(@Valid @RequestBody LoginReq req,
                                     HttpServletRequest request, HttpServletResponse response) {
        requireSignedOut(SecurityContextHolder.getContext());
        String email = normEmail(req.email());

        AppUser u = userRepo.findByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password"));

        if (!"LOCAL".equals(u.getAuthProvider()) || u.getPasswordHash() == null || u.getPasswordHash().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                    "This account uses Google login. Use Google or Reset Password to set a password.");
        }

        if (!encoder.matches(req.password(), u.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
        }

        if ("BANNED".equalsIgnoreCase(u.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Your account is banned.");
        }
        if ("TEMP_BLOCKED".equalsIgnoreCase(u.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Your account is temporarily blocked.");
        }

        if (!"ACTIVE".equals(u.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Account is not active.");
        }

        u.setLastActiveAt(Instant.now());
        saveUserAndAuthenticate(request, response, u);

        return Map.of("ok", true);
    }

    @PostMapping("/forgot")
    public Map<String, Object> forgot(@Valid @RequestBody ForgotReq req) {
        String email = normEmail(req.email());

        AppUser u = userRepo.findByEmail(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No account found for that email"));

        String token = makeToken();
        u.setResetToken(token);
        u.setResetTokenExpiresAt(Instant.now().plus(20, ChronoUnit.MINUTES));
        userRepo.save(u);

        // ✅ For student project: return reset link (no email sending required)
        String resetUrl = "/reset.html?token=" + token;

        return Map.of(
                "ok", true,
                "message", "Reset link generated",
                "resetUrl", resetUrl
        );
    }

    @PostMapping("/reset")
    public Map<String, Object> reset(@Valid @RequestBody ResetReq req) {
        String token = req.token().trim();

        AppUser u = userRepo.findByResetToken(token)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid reset token"));

        if (u.getResetTokenExpiresAt() == null || u.getResetTokenExpiresAt().isBefore(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Reset token expired. Try again.");
        }

        u.setPasswordHash(encoder.encode(req.newPassword()));
        u.setAuthProvider("LOCAL"); // now user can login locally too
        u.setResetToken(null);
        u.setResetTokenExpiresAt(null);
        u.setLastActiveAt(Instant.now());
        userRepo.save(u);

        return Map.of("ok", true);
    }
}

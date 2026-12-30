package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.identity.EmailVerification;
import com.unimatelk.identity.IdentityAttempts;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.LocalAccountPrincipal;
import com.unimatelk.security.LocalPasswordPolicy;
import com.unimatelk.security.SignInEmail;
import com.unimatelk.security.StudentSessions;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.staff.StaffSession;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.WebUtils;

import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/auth")
public class LocalAuthController {
    private static final String DUPLICATE_SIGNUP = "This email is already registered. Please Sign In (Google or Reset Password).";

    private final AppUserRepository userRepo;
    private EmailVerification verification;
    private IdentityAttempts attempts;
    private AdminAuthorization admins;
    private StaffSession staffSession;
    @Autowired(required = false) private StudentSessions studentSessions;

    @Autowired(required = false)
    void configureStaffSessions(AdminAuthorization admins, StaffSession staffSession) {
        this.admins = admins;
        this.staffSession = staffSession;
    }
    private final PasswordEncoder encoder = new BCryptPasswordEncoder();
    private final AuthenticationTrustResolver trustResolver = new AuthenticationTrustResolverImpl();
    private final HttpSessionSecurityContextRepository securityContexts = new HttpSessionSecurityContextRepository();
    // Match SecurityConfig's cookie repository and default XOR request handler.
    private final CsrfAuthenticationStrategy csrfAuthentication =
            new CsrfAuthenticationStrategy(CookieCsrfTokenRepository.withHttpOnlyFalse());

    public LocalAuthController(AppUserRepository userRepo) {
        this.userRepo = userRepo;
    }

    @Autowired(required = false)
    void configureEnrollment(EmailVerification verification, IdentityAttempts attempts) {
        this.verification = verification;
        this.attempts = attempts;
    }

    // -------- DTOs --------
    public record SignupReq(
            String name,
            String email,
            String password
    ) {
        @Override public String toString() { return "Local signup request"; }
    }

    public record LoginReq(
            String email,
            String password
    ) {
        @Override public String toString() { return "Local login request"; }
    }

    // -------- Helpers --------
    private void requireSignedOut(SecurityContext context) {
        if (trustResolver.isAuthenticated(context.getAuthentication())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Sign out before signing in or creating another account.");
        }
    }

    private void saveUserAndAuthenticate(HttpServletRequest request, HttpServletResponse response, AppUser u, long authenticatedVersion) {
        var existingSession = request.getSession(false);
        var session = existingSession != null ? existingSession : request.getSession();
        synchronized (WebUtils.getSessionMutex(session)) {
            // Re-read the session so overlapping local requests cannot replace the first login.
            requireSignedOut(securityContexts.loadDeferredContext(request).get());
            boolean signingUp = u.getId() == null;
            try {
                // Optimistic locking prevents a detached pre-reset account from writing stale credentials.
                userRepo.save(u);
            } catch (OptimisticLockingFailureException stale) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
            } catch (DataIntegrityViolationException persistenceFailure) {
                // The repository save transaction has already rolled back. Never authenticate this request.
                if (signingUp && isDuplicateEmail(persistenceFailure)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, DUPLICATE_SIGNUP);
                }
                throw persistenceFailure;
            }

            // Use the same servlet operation as Spring Security's default fixation strategy.
            if (existingSession != null) {
                request.changeSessionId();
            }
            // The password establishes local identity. Staff authority lives in AdminAuthorization.
            List<GrantedAuthority> auths = List.of(new SimpleGrantedAuthority("ROLE_STUDENT"));

            Map<String, Object> attrs = new HashMap<>();
            attrs.put("email", u.getEmail());
            attrs.put("name", u.getName());
            attrs.put("picture", u.getPictureUrl());

            LocalAccountPrincipal principal = new LocalAccountPrincipal(auths, attrs, u.getId(), authenticatedVersion, attempts != null);
            OAuth2AuthenticationToken authentication = new OAuth2AuthenticationToken(principal, auths, "local");

            if (admins != null && admins.isStaffIdentity(authentication, u)) {
                staffSession.begin(session, u.getId(), authenticatedVersion);
            }
            csrfAuthentication.onAuthentication(authentication, request, response);

            SecurityContext ctx = SecurityContextHolder.createEmptyContext();
            ctx.setAuthentication(authentication);
            securityContexts.saveContext(ctx, request, response);
            SecurityContextHolder.setContext(ctx);
            if (studentSessions != null && attempts != null && "STUDENT".equals(u.getRole())) {
                studentSessions.persist(request, response);
            }
        }
    }

    private static boolean isDuplicateEmail(DataIntegrityViolationException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation) {
                String key = violation.getConstraintName();
                return violation.getErrorCode() == 1062 && "23000".equals(violation.getSQLState())
                        && Set.of("users.uk_users_email", "uk_users_email", "users.uk_users_sign_in_email",
                                "uk_users_sign_in_email").contains(key == null ? "" : key);
            }
        }
        return false;
    }

    // -------- Endpoints --------

    @PostMapping("/signup")
    public ResponseEntity<Map<String, Object>> signup(@RequestBody SignupReq req,
                                      HttpServletRequest request, HttpServletResponse response) {
        requireSignedOut(SecurityContextHolder.getContext());
        if (verification != null) {
            verification.startEnrollment(req.email(), request.getRemoteAddr());
            return ResponseEntity.accepted().body(Map.of("ok", true));
        }
        LocalPasswordPolicy.requireNewPassword(req.password());
        String email = SignInEmail.normalize(req.email());
        if (email == null || req.name() == null || req.name().isBlank() || req.name().strip().length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid email or name");
        }

        if (userRepo.findByEmail(email).isPresent()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, DUPLICATE_SIGNUP);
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
        saveUserAndAuthenticate(request, response, u, u.getCredentialVersion());

        return ResponseEntity.ok(Map.of("ok", true));
    }

    @PostMapping("/login")
    public Map<String, Object> login(@RequestBody LoginReq req,
                                     HttpServletRequest request, HttpServletResponse response) {
        requireSignedOut(SecurityContextHolder.getContext());
        String email = SignInEmail.normalize(req.email());

        AppUser u;
        if (attempts != null) {
            attempts.admitLogin(request.getRemoteAddr(), email);
            u = email == null ? null : userRepo.findBySignInEmail(email).orElse(null);
            String hash = u != null && "LOCAL".equals(u.getAuthProvider()) && !u.isIdentityHeld() ? u.getPasswordHash() : null;
            if (!attempts.loginMatches(req.password(), hash)) throw invalidCredentials();
            if (!u.isEmailVerified()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Email verification required");
        } else {
            if (email == null || req.password() == null || req.password().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Email and password are required");
            }
            u = userRepo.findByEmail(email).orElseThrow(LocalAuthController::invalidCredentials);
            if (!"LOCAL".equals(u.getAuthProvider()) || u.getPasswordHash() == null || u.getPasswordHash().isBlank()) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,
                        "This account uses Google login. Use Google or Reset Password to set a password.");
            }
            if (!LocalPasswordPolicy.fitsBcrypt(req.password()) || !encoder.matches(req.password(), u.getPasswordHash())) {
                throw invalidCredentials();
            }
        }

        long verifiedVersion = u.getCredentialVersion();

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
        saveUserAndAuthenticate(request, response, u, verifiedVersion);

        return Map.of("ok", true);
    }

    private static ResponseStatusException invalidCredentials() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
    }
}

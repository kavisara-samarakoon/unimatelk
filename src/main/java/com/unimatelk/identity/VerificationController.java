package com.unimatelk.identity;

import com.unimatelk.security.SignInEmail;
import com.unimatelk.service.CurrentUserService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationTrustResolverImpl;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class VerificationController {
    private static final String BROWSER = VerificationController.class.getName() + ".proof";
    private final EmailVerification verification;
    private final LegacyMigration migration;
    private final CurrentUserService accounts;
    private final AuthenticationTrustResolverImpl trust = new AuthenticationTrustResolverImpl();

    VerificationController(EmailVerification verification, LegacyMigration migration, CurrentUserService accounts) {
        this.verification = verification;
        this.migration = migration;
        this.accounts = accounts;
    }

    record Address(String email) {
        @Override public String toString() { return "Verification address request"; }
    }
    record Confirm(String token, String name, String password) {
        @Override public String toString() { return "Enrollment confirmation"; }
    }
    record Prove(String email, String password) {
        @Override public String toString() { return "Migration password proof request"; }
    }
    record Complete(String token, String newPassword) {
        @Override public String toString() { return "Migration confirmation"; }
    }

    @GetMapping("/session")
    public Map<String, String> session(Authentication authentication) {
        try {
            accounts.requireUser(authentication);
            return Map.of("state", "authenticated");
        } catch (ResponseStatusException denied) {
            if (denied.getStatusCode().value() == 401) return Map.of("state", "anonymous");
            return Map.of("state", "Email verification required".equals(denied.getReason())
                    ? "verification_required" : "restricted");
        }
    }

    @PostMapping("/verification/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Boolean> resend(@RequestBody Address body, HttpServletRequest request, Authentication authentication) {
        requireSignedOut(authentication);
        verification.startEnrollment(body.email(), request.getRemoteAddr());
        return Map.of("ok", true);
    }

    @PostMapping("/verification/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void confirm(@RequestBody Confirm body, HttpServletRequest request, Authentication authentication) {
        requireSignedOut(authentication);
        verification.enroll(body.token(), body.name(), body.password(), request.getRemoteAddr());
    }

    @PostMapping("/migration/prove")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Boolean> prove(@RequestBody Prove body, HttpServletRequest request, Authentication authentication) {
        requireSignedOut(authentication);
        String email = SignInEmail.normalize(body.email());
        migration.admitProof(request.getRemoteAddr(), email);
        // Establish the same browser state regardless of eligibility or password result.
        var session = request.getSession();
        String secret;
        synchronized (session) {
            secret = (String) session.getAttribute(BROWSER);
            if (secret == null) {
                request.changeSessionId();
                secret = VerificationTokens.create();
                session.setAttribute(BROWSER, secret);
            }
        }
        if (migration.prove(email, body.password(), secret)) {
            verification.request(email, request.getRemoteAddr(), VerificationStore.Purpose.MIGRATE);
        }
        return Map.of("ok", true);
    }

    @PostMapping("/migration/complete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void complete(@RequestBody Complete body, HttpServletRequest request, Authentication authentication) {
        requireSignedOut(authentication);
        verification.checkRedemption(body.token(), request.getRemoteAddr());
        var session = request.getSession(false);
        migration.complete(body.token(), session == null ? null : (String) session.getAttribute(BROWSER), body.newPassword());
        if (session != null) session.invalidate();
    }

    private void requireSignedOut(Authentication authentication) {
        if (trust.isAuthenticated(authentication)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Sign out before continuing.");
        }
    }
}

package com.unimatelk.staff;

import com.webauthn4j.util.exception.WebAuthnException;
import com.unimatelk.audit.PrivilegedAudit;
import com.unimatelk.domain.AppUser;
import com.unimatelk.recovery.RecoveryLimits;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.List;
import java.util.Map;

import static com.unimatelk.audit.AuditEvent.Action;
import static com.unimatelk.staff.StaffWebAuthn.decode;
import static com.unimatelk.staff.StaffWebAuthn.encode;
import static com.unimatelk.staff.StaffSession.Purpose;

@RestController
@RequestMapping("/api/auth/staff")
@ConditionalOnProperty(name = "app.identity.mode", havingValue = "enforcing")
public class StaffMfaController {
    private final CurrentUserService current;
    private final AdminAuthorization admins;
    private final StaffSession sessions;
    private final StaffCredentialStore credentials;
    private final StaffWebAuthn webAuthn;
    private final StaffMfaOperations operations;
    private final PrivilegedAudit audit;
    private final SecureRandom random = new SecureRandom();
    private final RecoveryLimits attempts = new RecoveryLimits(Clock.systemUTC(), 60_000, 60, 30, 30, 20);

    StaffMfaController(CurrentUserService current, AdminAuthorization admins, StaffSession sessions,
                       StaffCredentialStore credentials, StaffWebAuthn webAuthn, StaffMfaOperations operations,
                       PrivilegedAudit audit) {
        this.current = current;
        this.admins = admins;
        this.sessions = sessions;
        this.credentials = credentials;
        this.webAuthn = webAuthn;
        this.operations = operations;
        this.audit = audit;
    }

    record Enrollment(String authorization) {
        @Override public String toString() { return "Staff enrollment request"; }
    }
    record Incoming(String id, String attestationObject, String clientDataJSON,
                    String authenticatorData, String signature, String userHandle) {
        @Override public String toString() { return "Staff WebAuthn response"; }
    }
    record Removal(String id, boolean lost) {}
    record Key(String id, boolean verified, boolean backupEligible, boolean pinned) {}

    @GetMapping
    public ResponseEntity<?> status(Authentication auth, HttpServletRequest request) {
        AppUser account = identity(auth);
        HttpSession session = request.getSession(false);
        boolean available = sessions.available(account.getId(), account.getCredentialVersion());
        var keys = available ? credentials.credentials(account.getId()).stream()
                .map(k -> new Key(encode(k.id()), k.verified(), k.backupEligible(),
                        sessions.isPinned(account.getId(), k.id()))).toList() : List.of();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                "configured", webAuthn.configured(), "available", available,
                "requiredVerifiedAuthenticators", 1,
                "active", admins.inspectApprovedAdmin(auth, account), "fresh", available && session != null
                        && sessions.fresh(session, account.getId(), account.getCredentialVersion()), "keys", keys));
    }

    @PostMapping("/register/options")
    public ResponseEntity<?> registerOptions(Authentication auth, HttpServletRequest request, @RequestBody Enrollment input) {
        var account = identity(auth);
        var session = admit(request, account);
        byte[] digest = enrollmentDigest(input.authorization());
        var keys = credentials.credentials(account.getId());
        StaffMfaOperations.requireRegistration(keys, sessions.fresh(session, account.getId(), account.getCredentialVersion()));
        credentials.enrollment(account.getId(), account.getCredentialVersion(), digest).orElseThrow(StaffSession::denied);
        byte[] challenge = issue(session, account, Purpose.REGISTER, digest);
        String username = "staff-" + account.getId();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                "challenge", encode(challenge), "timeout", 120000,
                "rp", Map.of("id", webAuthn.rpId(), "name", "UniMateLK"),
                "user", Map.of("id", encode(StaffWebAuthn.userHandle(account.getId())), "name", username, "displayName", username),
                "pubKeyCredParams", List.of(Map.of("type", "public-key", "alg", StaffWebAuthn.ALGORITHM)),
                "authenticatorSelection", Map.of("userVerification", "required", "residentKey", "discouraged"),
                "attestation", "none", "excludeCredentials", keys.stream().map(StaffMfaController::descriptor).toList()));
    }

    @PostMapping("/register/finish")
    public ResponseEntity<Void> register(Authentication auth, HttpServletRequest request, @RequestBody Incoming input) {
        perform(auth, request, Purpose.REGISTER, input);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{purpose:sign-in|step-up}/options")
    public ResponseEntity<?> assertionOptions(Authentication auth, HttpServletRequest request, @PathVariable String purpose) {
        var account = identity(auth);
        var session = admit(request, account);
        var keys = credentials.credentials(account.getId()).stream()
                .filter(k -> k.verified() && sessions.acceptsProof(account.getId(), k.id())).toList();
        if (keys.isEmpty()) throw StaffSession.denied();
        byte[] challenge = issue(session, account, assertionPurpose(purpose), null);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
                "challenge", encode(challenge), "rpId", webAuthn.rpId(), "timeout", 120000,
                "userVerification", "required", "allowCredentials", keys.stream().map(StaffMfaController::descriptor).toList()));
    }

    @PostMapping("/{purpose:sign-in|step-up}/finish")
    public ResponseEntity<Void> verify(Authentication auth, HttpServletRequest request, @PathVariable String purpose,
                                       @RequestBody Incoming input) {
        perform(auth, request, assertionPurpose(purpose), input);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/remove")
    public ResponseEntity<Void> remove(Authentication auth, HttpServletRequest request, @RequestBody Removal input) {
        var account = identity(auth);
        HttpSession session = admit(request, account);
        try {
            operations.remove(account, session, decode(input.id(), 1023), input.lost());
        } catch (ResponseStatusException denied) {
            audit.staffVerificationFailure(account.getId(), Action.STAFF_AUTHENTICATOR_REMOVE, denied.getStatusCode().value());
            throw denied;
        }
        return ResponseEntity.noContent().build();
    }

    private void perform(Authentication auth, HttpServletRequest request, Purpose purpose, Incoming input) {
        AppUser account = identity(auth);
        HttpSession session = admit(request, account);
        Action action = switch (purpose) {
            case REGISTER -> Action.STAFF_AUTHENTICATOR_REGISTER;
            case SIGN_IN -> Action.STAFF_MFA_ASSERT;
            case STEP_UP -> Action.STAFF_MFA_STEP_UP;
        };
        StaffSession.Attempt attempt = null;
        byte[] id = null;
        boolean completed = false;
        boolean activate = false;
        try {
            attempt = sessions.consume(session, account.getId(), account.getCredentialVersion(), purpose);
            id = decode(input.id(), 1023);
            byte[] client = decode(input.clientDataJSON(), 2048);
            if (purpose == Purpose.REGISTER) {
                operations.register(account, session, attempt, id, decode(input.attestationObject(), 4096), client);
            } else {
                activate = operations.assertKey(account, session, attempt, id,
                        input.userHandle() == null ? null : decode(input.userHandle(), 64),
                        decode(input.authenticatorData(), 1024), client, decode(input.signature(), 256));
            }
            completed = true;
        } catch (ResponseStatusException denied) {
            audit.staffVerificationFailure(account.getId(), action, denied.getStatusCode().value());
            throw denied;
        } catch (DataAccessException unavailable) {
            audit.staffVerificationFailure(account.getId(), action, 503);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Staff verification is temporarily unavailable.");
        } catch (WebAuthnException | IllegalArgumentException invalid) {
            audit.staffVerificationFailure(account.getId(), action, 403);
            throw StaffSession.denied();
        } finally {
            if (attempt != null) sessions.finish(request, session, attempt, completed, activate, id);
        }
    }

    private AppUser identity(Authentication auth) {
        AppUser account = current.requireUser(auth);
        if (!admins.isStaffIdentity(auth, account)) throw StaffSession.denied();
        return account;
    }

    private HttpSession admit(HttpServletRequest request, AppUser account) {
        HttpSession session = request.getSession(false);
        if (session == null || !webAuthn.configured() || !sessions.available(account.getId(), account.getCredentialVersion())) {
            throw StaffSession.denied();
        }
        if (!attempts.admit(request.getRemoteAddr(), null, account.getId())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Try again later.");
        }
        return session;
    }

    private byte[] issue(HttpSession session, AppUser account, Purpose purpose, byte[] enrollmentDigest) {
        byte[] challenge = new byte[32];
        random.nextBytes(challenge);
        sessions.issue(session, account.getId(), account.getCredentialVersion(), purpose, challenge, enrollmentDigest);
        return challenge;
    }

    private static byte[] enrollmentDigest(String value) {
        byte[] code = decode(value, 32);
        if (code.length != 32) throw StaffSession.denied();
        try { return MessageDigest.getInstance("SHA-256").digest(code); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException("Staff enrollment unavailable"); }
    }

    private static Purpose assertionPurpose(String purpose) {
        return "step-up".equals(purpose) ? Purpose.STEP_UP : Purpose.SIGN_IN;
    }

    private static Map<String, String> descriptor(StaffCredentialStore.Credential key) {
        return Map.of("id", encode(key.id()), "type", "public-key");
    }
}

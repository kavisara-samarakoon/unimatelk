package com.unimatelk.identity;

import com.unimatelk.audit.PrivilegedAudit;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.GoogleAccountPrincipal;
import com.unimatelk.service.AdminAuthorization;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import static com.unimatelk.audit.AuditEvent.Action;

@Service
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class ReenrollmentHolds {
    private final JdbcClient jdbc;
    private final IdentityRegistrationLock registration;
    private final AppUserRepository users;
    private final AdminAuthorization admins;
    private final PrivilegedAudit audit;
    private final Map<Integer, SecretKeySpec> keys;
    private final int activeVersion;

    ReenrollmentHolds(JdbcClient jdbc, IdentityRegistrationLock registration, AppUserRepository users,
                      AdminAuthorization admins, Environment env, PrivilegedAudit audit) {
        this.jdbc = jdbc;
        this.registration = registration;
        this.users = users;
        this.admins = admins;
        this.audit = audit;
        var configured = new HashMap<Integer, SecretKeySpec>();
        String ring = env.getProperty("app.identity.reenrollment.keys", "");
        activeVersion = env.getProperty("app.identity.reenrollment.active-key", Integer.class, 0);
        try {
            if (!ring.isBlank()) {
                for (String entry : ring.split(",", -1)) {
                    var fields = entry.split(":", 2);
                    int version = Integer.parseInt(fields[0]);
                    byte[] key = Base64.getDecoder().decode(fields[1]);
                    if (version <= 0 || key.length < 32 || configured.putIfAbsent(version,
                            new SecretKeySpec(key, "HmacSHA256")) != null) throw new IllegalArgumentException();
                }
            }
            if (configured.isEmpty() ? activeVersion != 0 : !configured.containsKey(activeVersion)) throw new IllegalArgumentException();
        } catch (RuntimeException invalid) {
            throw new IllegalArgumentException("Invalid reenrollment key configuration");
        }
        keys = Map.copyOf(configured);
    }

    /** Check under the identity registration lock in the same transaction as the dependent write. */
    public boolean blocks(String email, String googleSubject) {
        for (int version : jdbc.sql("""
                SELECT DISTINCT key_version FROM auth_reenrollment_hold WHERE released_at IS NULL
                """).query(Integer.class).list()) {
            if (!keys.containsKey(version)) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Identity verification is unavailable.");
            }
            if (has("EMAIL", version, email) || googleSubject != null && has("GOOGLE", version, google(googleSubject))) return true;
        }
        return false;
    }

    private boolean has(String kind, int version, String identifier) {
        if (identifier == null) return false;
        return jdbc.sql("""
                SELECT 1 FROM auth_reenrollment_hold
                WHERE identifier_kind=? AND key_version=? AND identifier_digest=? AND released_at IS NULL LIMIT 1
                """).params(kind, version, digest(kind, version, identifier)).query(Integer.class).optional().isPresent();
    }

    @Transactional(timeout = 5)
    public void place(Authentication auth, long caseId, String reason) {
        var actor = admins.requireAdmin(auth);
        String justification = requireReason(reason);
        if (keys.isEmpty()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Reenrollment holds are unavailable.");
        registration.lock();
        long target = caseTarget(caseId);
        var account = admins.requireSensitiveWriteTarget(auth, target, users);
        if (!"STUDENT".equals(account.getRole()) || !account.isEmailVerified() || admins.isApprovedAccountId(target)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A verified student account is required.");
        }
        if (jdbc.sql("SELECT 1 FROM auth_reenrollment_hold WHERE case_id=? AND released_at IS NULL LIMIT 1 FOR UPDATE")
                .param(caseId).query(Integer.class).optional().isPresent()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This case already has an active hold.");
        }
        insert(caseId, actor.getId(), "EMAIL", account.getSignInEmail(), justification);
        if (account.getGoogleSubject() != null) insert(caseId, actor.getId(), "GOOGLE", google(account.getGoogleSubject()), justification);
        audit.mutation(actor.getId(), Action.HOLD_PLACE, caseId, target, null, null, null, true);
    }

    @Transactional(timeout = 5)
    public void release(Authentication auth, long caseId, String reason) {
        var actor = admins.requireAdmin(auth);
        String justification = requireReason(reason);
        registration.lock();
        long target = caseTarget(caseId);
        admins.requireSensitiveWriteTarget(auth, target, users);
        int updated = jdbc.sql("""
                UPDATE auth_reenrollment_hold SET released_at=UTC_TIMESTAMP(3), released_by=?, release_reason=?, identifier_digest=NULL
                WHERE case_id=? AND released_at IS NULL
                """).params(actor.getId(), justification, caseId).update();
        if (updated == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Active reenrollment hold not found.");
        audit.mutation(actor.getId(), Action.HOLD_RELEASE, caseId, target, null, null, null, true);
    }

    private long caseTarget(long caseId) {
        return jdbc.sql("SELECT reported_user_id FROM moderation_cases WHERE id=?")
                .param(caseId).query(Long.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Moderation case not found."));
    }

    private void insert(long caseId, long actor, String kind, String identifier, String justification) {
        jdbc.sql("""
                INSERT INTO auth_reenrollment_hold
                    (case_id, identifier_kind, key_version, identifier_digest, justification, created_at, created_by)
                VALUES (?, ?, ?, ?, ?, UTC_TIMESTAMP(3), ?)
                """).params(caseId, kind, activeVersion, digest(kind, activeVersion, identifier), justification, actor).update();
    }

    private byte[] digest(String kind, int version, String identifier) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(keys.get(version));
            return mac.doFinal(("unimatelk-reenrollment\0" + kind + "\0" + identifier).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Reenrollment digest unavailable");
        }
    }

    private static String google(String subject) { return GoogleAccountPrincipal.ISSUER + "\0" + subject; }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank() || reason.strip().length() > 1000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a moderation justification of up to 1000 characters.");
        }
        return reason.strip();
    }
}

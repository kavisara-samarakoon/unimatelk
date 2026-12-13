package com.unimatelk.staff;

import com.unimatelk.audit.PrivilegedAudit;
import com.unimatelk.domain.AppUser;
import com.unimatelk.notice.SecurityNotice;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.AccountRevocation;
import com.unimatelk.service.AdminAuthorization;
import jakarta.servlet.http.HttpSession;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static com.unimatelk.audit.AuditEvent.Action;

@Service
@ConditionalOnProperty(name = "app.identity.mode", havingValue = "enforcing")
class StaffMfaOperations {
    private final AppUserRepository accounts;
    private final AdminAuthorization admins;
    private final StaffCredentialStore credentials;
    private final StaffWebAuthn verifier;
    private final PrivilegedAudit audit;
    private final ApplicationEventPublisher events;
    private final StaffSession sessions;

    StaffMfaOperations(AppUserRepository accounts, AdminAuthorization admins, StaffCredentialStore credentials,
                       StaffWebAuthn verifier, PrivilegedAudit audit, ApplicationEventPublisher events, StaffSession sessions) {
        this.accounts = accounts;
        this.admins = admins;
        this.credentials = credentials;
        this.verifier = verifier;
        this.audit = audit;
        this.events = events;
        this.sessions = sessions;
    }

    @Transactional(timeout = 5)
    public void register(AppUser account, HttpSession session, StaffSession.Attempt attempt,
                         byte[] id, byte[] attestation, byte[] clientData) {
        var locked = lock(account);
        sessions.check(session, attempt);
        var challenge = attempt.challenge();
        var keys = credentials.credentials(account.getId());
        var proof = sessions.provingKey(session, account.getId(), locked.getCredentialVersion());
        requireRegistration(keys, keys.stream().anyMatch(k -> k.verified() && Arrays.equals(k.id(), proof)));
        byte[] enrollment = credentials.enrollment(account.getId(), locked.getCredentialVersion(),
                challenge.enrollmentDigest()).orElseThrow(StaffSession::denied);
        var key = verifier.register(challenge.value(), id, attestation, clientData);
        sessions.check(session, attempt);
        try {
            credentials.insert(account.getId(), enrollment, key);
        } catch (DuplicateKeyException duplicate) {
            throw StaffSession.denied();
        }
        audit.mutation(account.getId(), Action.STAFF_AUTHENTICATOR_REGISTER, account.getId(), null, null, null, null, true);
        events.publishEvent(new SecurityNotice(SecurityNotice.Template.STAFF_KEY_REGISTERED, account.getId(),
                HexFormat.of().formatHex(enrollment), account.getSignInEmail()));
    }

    @Transactional(timeout = 5)
    public boolean assertKey(AppUser account, HttpSession session, StaffSession.Attempt attempt, byte[] id, byte[] handle,
                             byte[] data, byte[] client, byte[] signature) {
        lock(account);
        sessions.check(session, attempt);
        var challenge = attempt.challenge();
        var keys = credentials.credentials(account.getId());
        var key = keys.stream().filter(k -> k.verified() && Arrays.equals(k.id(), id)).findFirst()
                .orElseThrow(StaffSession::denied);
        var result = verifier.authenticate(challenge.value(), account.getId(), key, handle, data, client, signature);
        sessions.check(session, attempt);
        credentials.verified(account.getId(), id, result.counter(), result.backedUp());
        boolean active = keys.stream().filter(StaffCredentialStore.Credential::verified).count() >= 2;
        Action action = !active ? Action.STAFF_RECOVERY : challenge.purpose() == StaffSession.Purpose.STEP_UP
                ? Action.STAFF_MFA_STEP_UP : Action.STAFF_MFA_ASSERT;
        audit.mutation(account.getId(), action, account.getId(), null, null, null, null, true);
        return active;
    }

    @Transactional(timeout = 5)
    public void remove(AppUser account, HttpSession session, byte[] id, boolean lost) {
        var locked = lock(account);
        var keys = credentials.credentials(account.getId());
        var provingKey = sessions.provingKey(session, account.getId(), locked.getCredentialVersion());
        if (provingKey == null || Arrays.equals(provingKey, id)
                || keys.stream().noneMatch(k -> k.verified() && Arrays.equals(k.id(), provingKey))) throw StaffSession.denied();
        long remaining = keys.stream().filter(k -> k.verified() && !Arrays.equals(k.id(), id)).count();
        if (remaining < (lost ? 1 : 2) || !credentials.revoke(account.getId(), id)) throw StaffSession.denied();
        long version = Math.incrementExact(locked.getCredentialVersion());
        if (accounts.advanceStaffVersion(account.getId(), locked.getCredentialVersion(), version) != 1) throw StaffSession.denied();
        audit.mutation(account.getId(), Action.STAFF_AUTHENTICATOR_REMOVE, account.getId(), null, null, null, null, true);
        audit.mutation(account.getId(), Action.STAFF_SESSION_REVOKE, account.getId(), null, null, null, null, true);
        events.publishEvent(new SecurityNotice(SecurityNotice.Template.STAFF_KEY_REMOVED, account.getId(),
                Long.toString(version), account.getSignInEmail()));
        events.publishEvent(new AccountRevocation(account.getId(), version));
    }

    static void requireRegistration(List<StaffCredentialStore.Credential> keys, boolean fresh) {
        if (keys.size() >= 8 || !fresh && keys.stream().anyMatch(StaffCredentialStore.Credential::verified)) {
            throw StaffSession.denied();
        }
    }

    private AppUserRepository.AccountState lock(AppUser account) {
        if (!verifier.configured()) throw StaffSession.denied();
        var state = accounts.lockAccountState(account.getId()).orElseThrow(StaffSession::denied);
        account.authenticationEvidence().checkLocked(state);
        if (!"ADMIN".equals(state.getRole()) || !admins.eligibleForAdminAccess(account)) throw StaffSession.denied();
        return state;
    }
}

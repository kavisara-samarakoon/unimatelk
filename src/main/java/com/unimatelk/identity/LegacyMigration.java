package com.unimatelk.identity;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.LocalPasswordPolicy;
import com.unimatelk.security.AccountRevocation;
import com.unimatelk.service.AdminAuthorization;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class LegacyMigration {
    private final VerificationStore verification;
    private final IdentityAttempts attempts;
    private final AppUserRepository users;
    private final AdminAuthorization admins;
    private final JdbcClient jdbc;
    private final ApplicationEventPublisher events;

    LegacyMigration(VerificationStore verification, IdentityAttempts attempts, AppUserRepository users,
                    AdminAuthorization admins, JdbcClient jdbc, ApplicationEventPublisher events) {
        this.verification = verification;
        this.attempts = attempts;
        this.users = users;
        this.admins = admins;
        this.jdbc = jdbc;
        this.events = events;
    }

    void admitProof(String source, String email) {
        if (!attempts.migrationProof.admit(source, email)) throw IdentityAttempts.limited();
    }

    @Transactional(timeout = 5)
    public boolean prove(String email, String password, String browserSecret) {
        return attempts.proofWork(() -> {
            var account = email == null ? null : verification.lockAccount(email).orElse(null);
            boolean eligible = eligible(account);
            if (!attempts.matches(password, eligible ? account.getPasswordHash() : null) || !eligible) return false;

            long id = account.getId();
            byte[] digest = VerificationTokens.digest(browserSecret);
            jdbc.sql("DELETE FROM auth_migration_proof WHERE account_id = ? AND expires_at <= UTC_TIMESTAMP(3)")
                    .param(id).update();
            if (jdbc.sql("""
                    UPDATE auth_migration_proof SET expires_at = UTC_TIMESTAMP(3) + INTERVAL 10 MINUTE
                    WHERE account_id = ? AND browser_digest = ?
                    """).params(id, digest).update() > 0) return true;

            int slot = VerificationStore.freeSlot(jdbc.sql("SELECT slot FROM auth_migration_proof WHERE account_id = ? FOR UPDATE")
                    .param(id).query(Integer.class).list());
            return slot != 0 && jdbc.sql("""
                    INSERT INTO auth_migration_proof (account_id, slot, browser_digest, expires_at)
                    VALUES (?, ?, ?, UTC_TIMESTAMP(3) + INTERVAL 10 MINUTE)
                    """).params(id, slot, digest).update() == 1;
        });
    }

    @Transactional(timeout = 5)
    public void complete(String token, String browserSecret, String replacement) {
        if (browserSecret == null) throw VerificationStore.invalid();
        LocalPasswordPolicy.requireNewPassword(replacement);
        attempts.proofWork(() -> {
            var challenge = verification.lockChallenge(token, VerificationStore.Purpose.MIGRATE);
            var account = challenge.account();
            if (!eligible(account) || !liveProof(account.getId(), browserSecret)
                    || attempts.matches(replacement, account.getPasswordHash())) throw VerificationStore.invalid();

            var now = Instant.now();
            account.replacePassword(attempts.encode(replacement), now);
            account.verifyMailbox(challenge.email(), now);
            clearLegacyReset(account.getId());
            users.flush();
            verification.consume(challenge);
            jdbc.sql("DELETE FROM auth_migration_proof WHERE account_id = ?").param(account.getId()).update();
            jdbc.sql("UPDATE auth_migration_baseline SET completed_at = UTC_TIMESTAMP(3) WHERE account_id = ?")
                    .param(account.getId()).update();
            events.publishEvent(AccountRevocation.of(account));
            return null;
        });
    }

    private boolean eligible(AppUser account) {
        return account != null && !admins.isApprovedAccountId(account.getId()) && verification.eligible(account);
    }

    private boolean liveProof(long id, String secret) {
        return jdbc.sql("""
                SELECT slot FROM auth_migration_proof
                WHERE account_id = ? AND browser_digest = ? AND expires_at > UTC_TIMESTAMP(3) FOR UPDATE
                """).params(id, VerificationTokens.digest(secret)).query(Integer.class).optional().isPresent();
    }

    private void clearLegacyReset(long id) {
        jdbc.sql("UPDATE users SET reset_token = NULL, reset_token_expires_at = NULL WHERE id = ?")
                .param(id).update();
    }
}

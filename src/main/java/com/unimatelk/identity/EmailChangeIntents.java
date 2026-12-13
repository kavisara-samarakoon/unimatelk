package com.unimatelk.identity;

import com.unimatelk.domain.AppUser;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

@Repository
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
class EmailChangeIntents {
    private static final String SELECT = """
            SELECT old_email, new_email, credential_version, issued_account_row_version,
                   token_digest, issued_at, expires_at, consumed_at, cancelled_at
            FROM auth_email_change_intent WHERE account_id = ?
            """;
    private final JdbcClient jdbc;

    EmailChangeIntents(JdbcClient jdbc) { this.jdbc = jdbc; }

    Instant now() {
        return jdbc.sql("SELECT UTC_TIMESTAMP(3)").query(LocalDateTime.class).single().toInstant(ZoneOffset.UTC);
    }

    Optional<Intent> find(long accountId) { return read(SELECT, accountId); }

    /** All account-scoped writers already own the users row lock. */
    Optional<Intent> lock(long accountId) { return read(SELECT + " FOR UPDATE", accountId); }

    private Optional<Intent> read(String sql, long accountId) {
        return jdbc.sql(sql).param(accountId).query((row, index) -> new Intent(
                row.getString("old_email"), row.getString("new_email"), row.getLong("credential_version"),
                row.getLong("issued_account_row_version"), row.getBytes("token_digest"),
                instant(row, "issued_at"), instant(row, "expires_at"),
                instant(row, "consumed_at"), instant(row, "cancelled_at"))).optional();
    }

    void issue(long accountId, Intent intent, boolean replacement) {
        var values = new Object[]{intent.oldEmail(), intent.newEmail(), intent.credentialVersion(),
                intent.accountRowVersion(), intent.digest(), utc(intent.issuedAt()), utc(intent.expiresAt()), accountId};
        if (replacement) {
            int updated = jdbc.sql("""
                    UPDATE auth_email_change_intent SET old_email=?, new_email=?, credential_version=?,
                        issued_account_row_version=?, token_digest=?, issued_at=?, expires_at=?,
                        consumed_at=NULL, cancelled_at=NULL WHERE account_id=?
                          AND issued_at <= UTC_TIMESTAMP(3) - INTERVAL 60 SECOND
                    """).params(values).update();
            if (updated != 1) throw IdentityAttempts.limited();
        } else {
            jdbc.sql("""
                    INSERT INTO auth_email_change_intent (old_email, new_email, credential_version,
                        issued_account_row_version, token_digest, issued_at, expires_at, account_id)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """).params(values).update();
        }
    }

    void cancel(long accountId, Instant now) {
        jdbc.sql("UPDATE auth_email_change_intent SET cancelled_at=? WHERE account_id=?")
                .params(utc(now), accountId).update();
    }

    void consume(long accountId, Instant now) {
        jdbc.sql("UPDATE auth_email_change_intent SET consumed_at=? WHERE account_id=?")
                .params(utc(now), accountId).update();
    }

    boolean deliverable(long accountId, byte[] digest) {
        return jdbc.sql("""
                SELECT 1 FROM auth_email_change_intent i JOIN users u ON u.id=i.account_id
                WHERE i.account_id=? AND i.token_digest=? AND i.cancelled_at IS NULL AND i.consumed_at IS NULL
                  AND i.expires_at > UTC_TIMESTAMP(3) AND i.credential_version=u.credential_version
                  AND i.old_email=u.sign_in_email AND u.verified_email=u.sign_in_email
                  AND u.identity_hold=FALSE AND u.auth_provider='LOCAL' AND u.role='STUDENT' AND u.status='ACTIVE'
                """).params(accountId, digest).query(Integer.class).optional().isPresent();
    }

    /** Retain cancelled and consumed rows through expiry to preserve the durable cooldown. */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    @Transactional(timeout = 5)
    public int pruneExpired() {
        var expired = jdbc.sql("""
                SELECT account_id FROM auth_email_change_intent
                WHERE expires_at <= UTC_TIMESTAMP(3) AND issued_at <= UTC_TIMESTAMP(3) - INTERVAL 60 SECOND
                ORDER BY expires_at LIMIT 64 FOR UPDATE SKIP LOCKED
                """).query(Long.class).list();
        if (expired.isEmpty()) return 0;
        return jdbc.sql("DELETE FROM auth_email_change_intent WHERE account_id IN (:ids)")
                .param("ids", expired).update();
    }

    private static LocalDateTime utc(Instant time) { return LocalDateTime.ofInstant(time, ZoneOffset.UTC); }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        var timestamp = row.getObject(name, LocalDateTime.class);
        return timestamp == null ? null : timestamp.toInstant(ZoneOffset.UTC);
    }

    record Intent(String oldEmail, String newEmail, long credentialVersion, long accountRowVersion,
                  byte[] digest, Instant issuedAt, Instant expiresAt, Instant consumedAt, Instant cancelledAt) {
        boolean pendingFor(AppUser account, Instant now) {
            return cancelledAt == null && consumedAt == null && expiresAt.isAfter(now)
                    && oldEmail.equals(account.getSignInEmail()) && credentialVersion == account.getCredentialVersion()
                    && account.persistedRowVersion() >= accountRowVersion;
        }

        Instant retryAt() { return issuedAt.plus(60, ChronoUnit.SECONDS); }

        @Override public String toString() { return "Email-change intent"; }
    }
}

package com.unimatelk.staff;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

@Repository
public class StaffCredentialStore {
    private static final String CURRENT_CREDENTIALS = """
            FROM staff_webauthn_credential c
            JOIN staff_mfa_enrollment e ON e.id=c.enrollment_id AND e.account_id=c.account_id
            WHERE c.account_id=? AND c.revoked_at IS NULL AND e.revoked_at IS NULL
            """;
    private static final String CREDENTIALS = """
            SELECT c.credential_id,c.public_key,c.aaguid,c.signature_count,c.backup_eligible,c.backed_up,
                   e.operator_verified_at IS NOT NULL AS independently_verified
            """ + CURRENT_CREDENTIALS;
    private final JdbcClient jdbc;

    StaffCredentialStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    record Credential(byte[] id, byte[] publicKey, byte[] aaguid, long counter,
                      boolean backupEligible, boolean backedUp, boolean verified) {}

    List<Credential> credentials(long accountId) {
        return jdbc.sql(CREDENTIALS + " ORDER BY c.created_at,c.credential_id")
                .param(accountId).query(StaffCredentialStore::map).list();
    }

    public List<byte[]> verifiedCredentialIds(long accountId) {
        return jdbc.sql("SELECT c.credential_id\n" + CURRENT_CREDENTIALS + " AND e.operator_verified_at IS NOT NULL")
                .param(accountId).query((row, index) -> row.getBytes(1)).list();
    }

    Optional<byte[]> enrollment(long accountId, long version, byte[] digest) {
        return jdbc.sql("""
                SELECT e.id FROM staff_mfa_enrollment e
                WHERE e.account_id=? AND e.credential_version=? AND e.authorization_digest=?
                  AND e.consumed_at IS NULL AND e.revoked_at IS NULL AND e.expires_at>UTC_TIMESTAMP(6)
                """).params(accountId, version, digest).query((r, i) -> r.getBytes(1)).optional();
    }

    void insert(long accountId, byte[] enrollmentId, Credential key) {
        int consumed = jdbc.sql("""
                UPDATE staff_mfa_enrollment SET consumed_at=UTC_TIMESTAMP(6)
                WHERE id=? AND consumed_at IS NULL AND revoked_at IS NULL AND expires_at>UTC_TIMESTAMP(6)
                """).param(enrollmentId).update();
        if (consumed != 1) throw StaffSession.denied();
        jdbc.sql("""
                INSERT INTO staff_webauthn_credential
                  (credential_id,account_id,enrollment_id,public_key,aaguid,signature_count,backup_eligible,backed_up)
                VALUES (?,?,?,?,?,?,?,?)
                """).params(key.id(), accountId, enrollmentId, key.publicKey(), key.aaguid(), key.counter(),
                        key.backupEligible(), key.backedUp()).update();
    }

    void verified(long accountId, byte[] id, long counter, boolean backedUp) {
        jdbc.sql("""
                UPDATE staff_webauthn_credential SET signature_count=?,backed_up=?,last_verified_at=UTC_TIMESTAMP(6)
                WHERE account_id=? AND credential_id=? AND revoked_at IS NULL
                """).params(counter, backedUp, accountId, id).update();
    }

    boolean revoke(long accountId, byte[] id) {
        return jdbc.sql("""
                UPDATE staff_webauthn_credential SET revoked_at=UTC_TIMESTAMP(6)
                WHERE account_id=? AND credential_id=? AND revoked_at IS NULL
                """).params(accountId, id).update() == 1;
    }

    public void revokeAll(long accountId) {
        jdbc.sql("""
                UPDATE staff_webauthn_credential SET revoked_at=UTC_TIMESTAMP(6)
                WHERE account_id=? AND revoked_at IS NULL
                """).param(accountId).update();
    }

    private static Credential map(ResultSet row, int ignored) throws SQLException {
        return new Credential(row.getBytes(1), row.getBytes(2), row.getBytes(3), row.getLong(4),
                row.getBoolean(5), row.getBoolean(6), row.getBoolean(7));
    }
}

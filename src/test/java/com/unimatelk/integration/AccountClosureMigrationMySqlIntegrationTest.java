package com.unimatelk.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "UNIMATELK_ACCC_MIGRATION_TEST", matches = "true")
class AccountClosureMigrationMySqlIntegrationTest {
    @Test
    void emptyDatabaseRejectsPartialClosureAndReactivation() {
        var flyway = flyway("fresh", "20261210.06");
        flyway.migrate();
        assertEquals(17, flyway.info().applied().length);
        var jdbc = jdbc(flyway);
        insertLocal(jdbc, 71);
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE users SET status='DELETED' WHERE id=71"));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE users SET email=NULL WHERE id=71"));
        jdbc.update("""
                UPDATE users SET status='DELETED',name='Deleted account',email=NULL,verified_email=NULL,email_verified_at=NULL,
                    email_verification_method=NULL,auth_provider=NULL,password_hash=NULL,created_at=NULL,deleted_at=UTC_TIMESTAMP(3)
                WHERE id=71
                """);
        insertLocal(jdbc, 72);
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE status='DELETED' AND email IS NULL", Long.class));
        assertEquals(72L, jdbc.queryForObject("SELECT id FROM users WHERE sign_in_email='fixture@example.invalid'", Long.class));
        assertThrows(DataAccessException.class, () -> jdbc.update("""
                UPDATE users SET status='ACTIVE',deleted_at=NULL,created_at=UTC_TIMESTAMP(),email='other@example.invalid',
                    auth_provider='LOCAL',password_hash='synthetic' WHERE id=71
                """));
        assertThrows(DataAccessException.class,
                () -> jdbc.update("UPDATE users SET google_issuer='https://accounts.google.com' WHERE id=71"));
    }

    @Test
    void upgradePreservesExistingAccountsChatAndPendingEmailChange() {
        var baseline = flyway("upgrade", "20261210.05");
        baseline.migrate();
        assertEquals(16, baseline.info().applied().length);
        var jdbc = jdbc(baseline);
        insertLocal(jdbc, 71);
        jdbc.update("""
                INSERT INTO users(id,email,name,role,status,auth_provider,google_issuer,google_subject,
                    verified_email,email_verified_at,email_verification_method)
                VALUES (72,'google@example.invalid','Synthetic Google','STUDENT','ACTIVE','GOOGLE',
                    'https://accounts.google.com','synthetic-subject','google@example.invalid',UTC_TIMESTAMP(3),'MAILBOX')
                """);
        jdbc.update("INSERT INTO chat_rooms(id) VALUES (71)");
        jdbc.update("INSERT INTO chat_members (room_id,user_id) VALUES (71,71),(71,72)");
        jdbc.update("INSERT INTO messages (room_id,sender_user_id,type,content) VALUES (71,71,'TEXT','Synthetic history')");
        jdbc.update("""
                INSERT INTO auth_email_change_intent (account_id,old_email,new_email,credential_version,
                    issued_account_row_version,token_digest,issued_at,expires_at)
                VALUES (71,'fixture@example.invalid','new@example.invalid',0,0,UNHEX(SHA2('synthetic',256)),
                    UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)+INTERVAL 1 HOUR)
                """);
        jdbc.update("UPDATE auth_identity_cutover SET enforcement_at=UTC_TIMESTAMP(3) WHERE id=1");
        var latest = flyway("upgrade", "20261210.06");
        assertEquals(1, latest.migrate().migrationsExecuted);
        assertEquals(17, latest.info().applied().length);
        assertEquals("fixture@example.invalid", jdbc.queryForObject("SELECT verified_email FROM users WHERE id=71", String.class));
        assertEquals("synthetic-subject", jdbc.queryForObject("SELECT google_subject FROM users WHERE id=72", String.class));
        assertEquals("Synthetic history", jdbc.queryForObject("SELECT content FROM messages WHERE room_id=71", String.class));
        assertEquals("new@example.invalid", jdbc.queryForObject("SELECT new_email FROM auth_email_change_intent WHERE account_id=71", String.class));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE deleted_at IS NOT NULL", Long.class));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM chat_rooms WHERE archived_at IS NOT NULL", Long.class));
    }

    private static void insertLocal(JdbcTemplate jdbc, long id) {
        jdbc.update("""
                INSERT INTO users(id,email,name,role,status,auth_provider,password_hash,verified_email,
                    email_verified_at,email_verification_method)
                VALUES (?,'fixture@example.invalid','Synthetic Local','STUDENT','ACTIVE','LOCAL','synthetic-hash',
                    'fixture@example.invalid',UTC_TIMESTAMP(3),'MAILBOX')
                """, id);
    }

    private static JdbcTemplate jdbc(Flyway flyway) {
        return new JdbcTemplate(flyway.getConfiguration().getDataSource());
    }

    private static Flyway flyway(String fixture, String target) {
        var env = new HashMap<>(System.getenv());
        String url = env.get("UNIMATELK_ACCC_" + fixture.toUpperCase(java.util.Locale.ROOT) + "_URL");
        if (url == null || !url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/unimatelk_accc_" + fixture + "(?:_[a-z0-9]+)?_disposable")) {
            throw new IllegalStateException("Expected a dedicated ACC-C migration fixture");
        }
        env.put("UNIMATELK_TEST_DB_URL", url);
        var settings = B02MySqlIntegrationTest.validateDisposableConfig(env);
        return Flyway.configure().dataSource(url, settings.get("spring.datasource.username").toString(),
                settings.get("spring.datasource.password").toString()).target(target).load();
    }
}

package com.unimatelk.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "UNIMATELK_ACCB_MIGRATION_TEST", matches = "true")
class EmailChangeMigrationMySqlIntegrationTest {
    private static final String PASSWORD = "Synthetic-upgrade-password";
    private static final String HASH = new BCryptPasswordEncoder(4).encode(PASSWORD);

    @Test
    void freshSchemaEnforcesIntentConstraintsAndPreservesCanonicalUniqueness() {
        var flyway = flyway("FRESH", "20261210.05");
        flyway.migrate();
        var jdbc = jdbc(flyway);
        assertEquals(16, flyway.info().applied().length);
        assertEquals("20261210.05", flyway.info().current().getVersion().getVersion());
        seed(jdbc);
        intent(jdbc, 51, "new@example.invalid", 1, 24);
        intent(jdbc, 52, "new@example.invalid", 2, 24); // Intents do not reserve a destination.
        assertThrows(DataAccessException.class, () -> intent(jdbc, 51, "another@example.invalid", 3, 24));
        assertThrows(DataAccessException.class, () -> intent(jdbc, 53, "another@example.invalid", 2, 24)); // Digest reuse.
        assertThrows(DataAccessException.class, () -> intent(jdbc, 53, "another@example.invalid", 3, 25));
        assertThrows(DataAccessException.class, () -> intent(jdbc, 53, "third@example.invalid", 3, 24));
        assertThrows(DataAccessException.class, () -> intent(jdbc, 999, "another@example.invalid", 3, 24));
        assertThrows(DataAccessException.class, () -> jdbc.update("""
                UPDATE auth_email_change_intent SET consumed_at=issued_at, cancelled_at=issued_at WHERE account_id=51
                """));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE users SET email='new@example.invalid' WHERE id=51"));
        jdbc.update("UPDATE users SET email='new@example.invalid', verified_email='new@example.invalid' WHERE id=51");
        assertThrows(DataAccessException.class, () -> jdbc.update("""
                UPDATE users SET email=' NEW@example.invalid ', verified_email='new@example.invalid' WHERE id=52
                """));
        assertEquals("peer@example.invalid", jdbc.queryForObject("SELECT sign_in_email FROM users WHERE id=52", String.class));
    }

    @Test
    void upgradesTheFifteenMigrationCheckpointWithVerifiedLocalAndGoogleData() {
        var baseline = flyway("UPGRADE", "20261210.04");
        baseline.migrate();
        assertEquals(15, baseline.info().applied().length);
        var jdbc = jdbc(baseline);
        seed(jdbc);
        jdbc.update("UPDATE auth_identity_cutover SET enforcement_at=UTC_TIMESTAMP(3) WHERE id=1");
        jdbc.update("INSERT INTO preferences (user_id, sleep_schedule) VALUES (51,3)");
        jdbc.update("INSERT INTO chat_rooms (id) VALUES (51)");
        jdbc.update("INSERT INTO chat_members (room_id,user_id) VALUES (51,51),(51,54)");
        var latest = flyway("UPGRADE", "20261210.05");
        assertEquals(1, latest.migrate().migrationsExecuted);
        assertEquals(16, latest.info().applied().length);
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM auth_email_change_intent", Long.class));
        assertEquals("local@example.invalid", jdbc.queryForObject("SELECT verified_email FROM users WHERE id=51", String.class));
        assertEquals(HASH, jdbc.queryForObject("SELECT password_hash FROM users WHERE id=51", String.class));
        assertEquals("synthetic-google", jdbc.queryForObject("SELECT google_subject FROM users WHERE id=54", String.class));
        assertEquals("google@example.invalid", jdbc.queryForObject("SELECT verified_email FROM users WHERE id=54", String.class));
        assertEquals(3, jdbc.queryForObject("SELECT sleep_schedule FROM preferences WHERE user_id=51", Integer.class));
        assertEquals(2L, jdbc.queryForObject("SELECT COUNT(*) FROM chat_members WHERE room_id=51", Long.class));
        assertTrue(jdbc.queryForObject("SELECT enforcement_at IS NOT NULL FROM auth_identity_cutover WHERE id=1", Boolean.class));
    }

    private static void seed(JdbcTemplate jdbc) {
        jdbc.update("""
                INSERT INTO users(id,email,name,role,status,auth_provider,password_hash,google_issuer,google_subject,
                                  verified_email,email_verified_at,email_verification_method)
                VALUES (51,'local@example.invalid','Synthetic Local','STUDENT','ACTIVE','LOCAL',?,NULL,NULL,
                        'local@example.invalid',UTC_TIMESTAMP(3),'MAILBOX'),
                       (52,'peer@example.invalid','Synthetic Peer','STUDENT','ACTIVE','LOCAL',?,NULL,NULL,
                        'peer@example.invalid',UTC_TIMESTAMP(3),'MAILBOX'),
                       (53,'third@example.invalid','Synthetic Third','STUDENT','ACTIVE','LOCAL',?,NULL,NULL,
                        'third@example.invalid',UTC_TIMESTAMP(3),'MAILBOX'),
                       (54,'google@example.invalid','Synthetic Google','STUDENT','ACTIVE','GOOGLE',NULL,'https://accounts.google.com',
                        'synthetic-google','google@example.invalid',UTC_TIMESTAMP(3),'MAILBOX')
                """, HASH, HASH, HASH);
    }

    private static void intent(JdbcTemplate jdbc, long accountId, String target, int token, int hours) {
        jdbc.update("""
                INSERT INTO auth_email_change_intent (account_id,old_email,new_email,credential_version,
                    issued_account_row_version,token_digest,issued_at,expires_at)
                VALUES (?, COALESCE((SELECT sign_in_email FROM users WHERE id=?),'missing@example.invalid'), ?, 0, 0,
                    UNHEX(SHA2(?,256)), UTC_TIMESTAMP(3), TIMESTAMPADD(HOUR,?,UTC_TIMESTAMP(3)))
                """, accountId, accountId, target, Integer.toString(token), hours);
    }

    private static JdbcTemplate jdbc(Flyway flyway) {
        return new JdbcTemplate(flyway.getConfiguration().getDataSource());
    }

    private static Flyway flyway(String fixture, String target) {
        var env = new HashMap<>(System.getenv());
        String url = env.get("UNIMATELK_ACCB_" + fixture + "_URL");
        if (url == null || !url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/unimatelk_accb_"
                + fixture.toLowerCase(java.util.Locale.ROOT) + "_[a-z0-9]+_disposable")) {
            throw new IllegalStateException("Expected a dedicated ACC-B migration fixture");
        }
        env.put("UNIMATELK_TEST_DB_URL", url);
        var settings = B02MySqlIntegrationTest.validateDisposableConfig(env);
        return Flyway.configure().dataSource(url, settings.get("spring.datasource.username").toString(),
                settings.get("spring.datasource.password").toString()).target(target).load();
    }
}

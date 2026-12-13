package com.unimatelk.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "UNIMATELK_ACCD_MIGRATION_TEST", matches = "true")
class RoommateAvailabilityMigrationMySqlIntegrationTest {
    private static final String CLOSE = """
            UPDATE users SET status='DELETED', name='Deleted account', email=NULL, created_at=NULL,
                auth_provider=NULL, password_hash=NULL, verified_email=NULL, email_verified_at=NULL,
                email_verification_method=NULL, deleted_at=UTC_TIMESTAMP(3)%s WHERE id=?
            """;

    @Test
    void freshInstallDefaultsToSeekingAndEnforcesBothConstraints() {
        var flyway = flyway("fresh", "20261211.01");
        assertEquals(18, flyway.migrate().migrationsExecuted);
        var jdbc = new JdbcTemplate(flyway.getConfiguration().getDataSource());
        insertLocal(jdbc, 71);
        assertEquals(1, seeking(jdbc, 71));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE users SET roommate_seeking=2 WHERE id=71"));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE users SET roommate_seeking=NULL WHERE id=71"));
        assertThrows(DataAccessException.class, () -> jdbc.update(CLOSE.formatted(""), 71));
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM users WHERE id=71", String.class));
        jdbc.update(CLOSE.formatted(", roommate_seeking=0"), 71);
        assertEquals(0, seeking(jdbc, 71));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE users SET roommate_seeking=1 WHERE id=71"));
        insertLocal(jdbc, 72);
        assertEquals(1, seeking(jdbc, 72));
    }

    @Test
    void upgradeFromAccCPreservesAccountsRequestsAndArchivedHistory() {
        var baseline = flyway("upgrade", "20261210.06");
        assertEquals(17, baseline.migrate().migrationsExecuted);
        var jdbc = new JdbcTemplate(baseline.getConfiguration().getDataSource());
        insertLocal(jdbc, 71);
        insertLocal(jdbc, 72);
        jdbc.update(CLOSE.formatted(""), 72);
        jdbc.update("""
                INSERT INTO users(id,email,name,role,status,auth_provider,google_issuer,google_subject,
                    verified_email,email_verified_at,email_verification_method)
                VALUES (73,'google@example.invalid','Synthetic Google','STUDENT','ACTIVE','GOOGLE',
                    'https://accounts.google.com','synthetic-subject','google@example.invalid',UTC_TIMESTAMP(3),'MAILBOX')
                """);
        jdbc.update("UPDATE auth_identity_cutover SET enforcement_at=UTC_TIMESTAMP(3) WHERE id=1");
        jdbc.update("INSERT INTO profiles(user_id,campus,degree,year_of_study,gender,gender_preference) VALUES (71,'Synthetic campus','Computing',2,'MALE','MALE')");
        jdbc.update("INSERT INTO preferences(user_id,sleep_schedule) VALUES (71,3)");
        jdbc.update("INSERT INTO match_requests(from_user_id,to_user_id,status,purpose) VALUES (71,73,'PENDING','ROOMMATE')");
        jdbc.update("INSERT INTO chat_rooms(id,archived_at,history_blocked) VALUES (71,UTC_TIMESTAMP(3),TRUE)");
        jdbc.update("INSERT INTO chat_members(room_id,user_id) VALUES (71,71),(71,72)");
        jdbc.update("INSERT INTO messages(room_id,sender_user_id,type,content) VALUES (71,72,'TEXT','Synthetic history')");
        jdbc.update("UPDATE users SET account_row_version=9, credential_version=4 WHERE id=71");

        var latest = flyway("upgrade", "20261211.01");
        assertEquals(1, latest.migrate().migrationsExecuted);
        assertEquals(18, latest.info().applied().length);
        latest.validate();
        assertEquals(1, seeking(jdbc, 71));
        assertEquals(0, seeking(jdbc, 72));
        assertEquals(1, seeking(jdbc, 73));
        assertEquals("synthetic-subject", jdbc.queryForObject("SELECT google_subject FROM users WHERE id=73", String.class));
        assertEquals("local-71@example.invalid", jdbc.queryForObject("SELECT verified_email FROM users WHERE id=71", String.class));
        assertEquals(4L, jdbc.queryForObject("SELECT credential_version FROM users WHERE id=71", Long.class));
        assertEquals(9L, jdbc.queryForObject("SELECT account_row_version FROM users WHERE id=71", Long.class));
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM match_requests WHERE from_user_id=71", String.class));
        assertEquals("Synthetic history", jdbc.queryForObject("SELECT content FROM messages WHERE room_id=71", String.class));
        assertTrue(jdbc.queryForObject("SELECT history_blocked FROM chat_rooms WHERE id=71", Boolean.class));
        assertTrue(jdbc.queryForObject("SELECT enforcement_at IS NOT NULL FROM auth_identity_cutover WHERE id=1", Boolean.class));
        assertEquals(3, jdbc.queryForObject("SELECT sleep_schedule FROM preferences WHERE user_id=71", Integer.class));
    }

    private static int seeking(JdbcTemplate jdbc, long id) {
        return jdbc.queryForObject("SELECT roommate_seeking+0 FROM users WHERE id=?", Integer.class, id);
    }

    private static void insertLocal(JdbcTemplate jdbc, long id) {
        String email = "local-" + id + "@example.invalid";
        jdbc.update("""
                INSERT INTO users(id,email,name,role,status,auth_provider,password_hash,verified_email,
                    email_verified_at,email_verification_method)
                VALUES (?,?,'Synthetic Local','STUDENT','ACTIVE','LOCAL','synthetic-hash',?,UTC_TIMESTAMP(3),'MAILBOX')
                """, id, email, email);
    }

    private static Flyway flyway(String fixture, String target) {
        var env = new HashMap<>(System.getenv());
        String url = env.get("UNIMATELK_ACCD_" + fixture.toUpperCase(Locale.ROOT) + "_URL");
        if (url == null || !url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/unimatelk_accd_"
                + fixture + "_[a-z0-9]+_disposable")) {
            throw new IllegalStateException("Expected a dedicated ACC-D migration fixture");
        }
        env.put("UNIMATELK_TEST_DB_URL", url);
        var settings = B02MySqlIntegrationTest.validateDisposableConfig(env);
        return Flyway.configure().dataSource(url, settings.get("spring.datasource.username").toString(),
                settings.get("spring.datasource.password").toString()).target(target).load();
    }
}

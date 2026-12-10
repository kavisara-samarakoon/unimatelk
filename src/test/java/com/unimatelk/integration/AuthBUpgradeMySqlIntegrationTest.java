package com.unimatelk.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "UNIMATELK_AUTHB_UPGRADE_TEST", matches = "true")
class AuthBUpgradeMySqlIntegrationTest {
    @Test
    void upgradePreservesStableIdsAndDependentRecordsAndHoldsUnsupportedIdentity() {
        var baseline = flyway("UPGRADE", "20260307.01");
        baseline.migrate();
        var jdbc = new JdbcTemplate(baseline.getConfiguration().getDataSource());
        insert(jdbc, 41, " Exhibit+Alias@Example.Invalid ");
        insert(jdbc, 42, "example." + "z".repeat(68) + "@example.invalid");
        jdbc.update("""
                INSERT INTO users(id,email,name,role,status,auth_provider,google_issuer,google_subject)
                VALUES (43,'display@example.invalid','Synthetic Google','STUDENT','TEMP_BLOCKED','GOOGLE',
                    'https://accounts.google.com','synthetic-google-subject')
                """);
        jdbc.update("""
                INSERT INTO profiles(user_id,campus,degree,year_of_study,gender,gender_preference,profile_photo_path)
                VALUES (41,'Synthetic campus','Synthetic degree',1,'MALE','MALE','/uploads/profiles/41/fixture.png')
                """);
        jdbc.update("INSERT INTO preferences(user_id,sleep_schedule) VALUES (41,3)");
        jdbc.update("INSERT INTO match_requests(id,from_user_id,to_user_id,status,purpose) VALUES (41,41,43,'ACCEPTED','SOCIAL')");
        jdbc.update("INSERT INTO chat_rooms(id) VALUES (41)");
        jdbc.update("INSERT INTO chat_members(id,room_id,user_id) VALUES (41,41,41),(42,41,43)");
        jdbc.update("INSERT INTO messages(id,room_id,sender_user_id,type,attachment_url) VALUES (41,41,41,'IMAGE','/uploads/chat/41/fixture.png')");
        jdbc.update("INSERT INTO chat_message_reads(member_id,message_id) VALUES (42,41)");
        jdbc.update("INSERT INTO reports(id,reporter_user_id,reported_user_id,reason) VALUES (41,41,43,'Synthetic report')");
        jdbc.update("INSERT INTO moderation_cases(id,reported_user_id,status) VALUES (41,43,'OPEN')");

        flyway("UPGRADE", "latest").migrate();
        assertEquals(" Exhibit+Alias@Example.Invalid ", jdbc.queryForObject("SELECT email FROM users WHERE id=41", String.class));
        assertEquals("exhibit+alias@example.invalid", jdbc.queryForObject("SELECT sign_in_email FROM users WHERE id=41", String.class));
        assertFalse(jdbc.queryForObject("SELECT identity_hold FROM users WHERE id=41", Boolean.class));
        assertTrue(jdbc.queryForObject("SELECT identity_hold FROM users WHERE id=42", Boolean.class));
        assertEquals("synthetic-google-subject", jdbc.queryForObject("SELECT google_subject FROM users WHERE id=43", String.class));
        assertEquals("TEMP_BLOCKED", jdbc.queryForObject("SELECT status FROM users WHERE id=43", String.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM auth_migration_baseline", Integer.class));
        assertEquals("/uploads/profiles/41/fixture.png", jdbc.queryForObject("SELECT profile_photo_path FROM profiles WHERE user_id=41", String.class));
        assertEquals("/uploads/chat/41/fixture.png", jdbc.queryForObject("SELECT attachment_url FROM messages WHERE id=41", String.class));
        assertEquals("SOCIAL", jdbc.queryForObject("SELECT purpose FROM match_requests WHERE id=41", String.class));
        assertEquals(3, jdbc.queryForObject("SELECT sleep_schedule FROM preferences WHERE user_id=41", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM chat_message_reads WHERE member_id=42 AND message_id=41", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM reports WHERE id=41 AND reported_user_id=43", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM moderation_cases WHERE id=41 AND reported_user_id=43", Integer.class));
    }

    @Test
    void canonicalCollisionAbortsWithoutMergingOrChangingAddresses() {
        var baseline = flyway("COLLISION", "20260307.01");
        baseline.migrate();
        var jdbc = new JdbcTemplate(baseline.getConfiguration().getDataSource());
        insert(jdbc, 41, "collision@example.invalid");
        insert(jdbc, 42, " collision@example.invalid");
        assertThrows(FlywayException.class, () -> flyway("COLLISION", "latest").migrate());
        assertEquals("collision@example.invalid", jdbc.queryForObject("SELECT email FROM users WHERE id=41", String.class));
        assertEquals(" collision@example.invalid", jdbc.queryForObject("SELECT email FROM users WHERE id=42", String.class));
        assertEquals(0, jdbc.queryForObject("""
                SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE()
                AND table_name='users' AND column_name='sign_in_email'
                """, Integer.class));
    }

    private static void insert(JdbcTemplate jdbc, long id, String email) {
        jdbc.update("""
                INSERT INTO users(id,email,name,role,status,auth_provider,password_hash)
                VALUES (?,?,'Synthetic local','STUDENT','ACTIVE','LOCAL','synthetic preserved credential')
                """, id, email);
    }

    private static Flyway flyway(String fixture, String target) {
        var env = new HashMap<>(System.getenv());
        var url = env.get("UNIMATELK_AUTHB_" + fixture + "_URL");
        String prefix = fixture.toLowerCase(java.util.Locale.ROOT);
        if (url == null || !url.matches("jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/unimatelk_authb_" + prefix + "_[a-z0-9]+_disposable")) {
            throw new IllegalStateException("Expected a dedicated AUTH-B " + prefix + " fixture schema");
        }
        env.put("UNIMATELK_TEST_DB_URL", url);
        var settings = B02MySqlIntegrationTest.validateDisposableConfig(env);
        return Flyway.configure().dataSource(url, settings.get("spring.datasource.username").toString(),
                settings.get("spring.datasource.password").toString()).target(target).load();
    }
}

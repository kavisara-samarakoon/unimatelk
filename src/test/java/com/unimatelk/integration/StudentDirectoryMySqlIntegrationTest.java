package com.unimatelk.integration;

import com.unimatelk.identity.VerificationMailer;
import com.unimatelk.support.TestAccountSessions;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringBootTest(properties = {"app.identity.mode=enforcing", "app.identity.base-url=https://synthetic.example.invalid",
        "app.identity.reenrollment.active-key=1",
        "app.identity.reenrollment.keys=1:c3ludGhldGljLWFjYy1jLXRlc3Qta2V5LW9ubHktMzItYnl0ZXM=",
        "spring.jpa.show-sql=false", "logging.level.org.flywaydb=INFO"})
@ContextConfiguration(initializers = B02MySqlIntegrationTest.DisposableDatabaseGuard.class)
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DIRECTORY_TEST", matches = "true")
@Import(StudentDirectoryMySqlIntegrationTest.Fixture.class)
@DirtiesContext
class StudentDirectoryMySqlIntegrationTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SEARCH = "/api/users/discover";
    private static final String ID_PATTERN = "ULK(?:-[0-9A-F]{4}){5}";

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean
        FlywayMigrationStrategy directoryUpgrade() {
            return latest -> {
                var source = latest.getConfiguration().getDataSource();
                var jdbc = new JdbcTemplate(source);
                assertTrue(jdbc.queryForObject("SELECT DATABASE()", String.class).matches("unimatelk_directory(?:_[a-z0-9]+)?_disposable"));
                var baseline = Flyway.configure().dataSource(source).locations("classpath:db/migration").load();
                assertEquals(22, baseline.migrate().migrationsExecuted);
                for (int id = 10; id <= 21; id++) {
                    account(jdbc, id, "Needle " + id, id == 13 ? "ADMIN" : "STUDENT", id != 19);
                    jdbc.update("""
                            INSERT INTO profiles(user_id,campus,degree,year_of_study,gender,gender_preference,phone,bio)
                            VALUES (?,?,'Computing',2,?,'ANY','555-0101','A synthetic %_ detail')
                            """, id, id == 10 ? "Home campus" : "Other campus", id == 11 ? "MALE" : "FEMALE");
                }
                jdbc.update("UPDATE users SET roommate_seeking=0 WHERE id=11");
                jdbc.update("UPDATE users SET status='BANNED' WHERE id=14");
                jdbc.update("""
                        UPDATE users SET status='DELETED', name='Deleted account', email=NULL, created_at=NULL,
                            auth_provider=NULL, password_hash=NULL, verified_email=NULL, email_verified_at=NULL,
                            email_verification_method=NULL, roommate_seeking=0, deleted_at=UTC_TIMESTAMP(3) WHERE id=15
                        """);
                jdbc.update("UPDATE users SET password_hash=NULL WHERE id=18");
                jdbc.update("INSERT INTO blocks(blocker_user_id,blocked_user_id) VALUES (10,16),(17,10),(13,16)");
                jdbc.update("INSERT INTO match_requests(from_user_id,to_user_id,status,purpose) VALUES (10,12,'PENDING','SOCIAL')");
                jdbc.update("INSERT INTO chat_rooms(id) VALUES (71)");
                jdbc.update("INSERT INTO chat_members(room_id,user_id) VALUES (71,10),(71,12)");
                jdbc.update("INSERT INTO messages(room_id,sender_user_id,type,content) VALUES (71,10,'TEXT','Existing history')");
                jdbc.update("UPDATE auth_identity_cutover SET enforcement_at=UTC_TIMESTAMP(3) WHERE id=1");
                assertEquals(1, latest.migrate().migrationsExecuted);
                assertEquals(0, latest.migrate().migrationsExecuted);
                latest.validate();
            };
        }
    }

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean(name = "verificationMailer") VerificationMailer verificationMailer;
    private MockMvc mvc;

    @BeforeEach void mvc() { mvc = webAppContextSetup(context).apply(springSecurity()).build(); }

    @Test
    void backfillPreservesExistingIdentityAndHistoryAndProtectsIssuedIds() throws Exception {
        assertEquals(11L, jdbc.queryForObject("SELECT COUNT(*) FROM user_public_ids WHERE user_id BETWEEN 10 AND 21", Long.class));
        assertEquals(0L, jdbc.queryForObject("SELECT COUNT(*) FROM user_public_ids WHERE user_id=15", Long.class));
        assertEquals("Existing history", jdbc.queryForObject("SELECT content FROM messages WHERE room_id=71", String.class));
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM match_requests WHERE from_user_id=10 AND to_user_id=12", String.class));
        String original = publicId(20);
        jdbc.update("UPDATE profiles SET bio='A later revision' WHERE user_id=20");
        assertEquals(original, publicId(20));
        assertThrows(DataAccessException.class, () -> jdbc.update("UPDATE user_public_ids SET public_id=RANDOM_BYTES(10) WHERE user_id=20"));
        assertThrows(DataAccessException.class, () -> jdbc.update("""
                INSERT INTO user_public_ids(user_id,public_id)
                SELECT 15,public_id FROM user_public_ids WHERE user_id=20
                """));
        assertEquals(original, publicId(20));
    }

    @Test
    void concurrentInsertionsAllocateDifferentIdsWithoutAnApplicationSideRace() throws Exception {
        try (var executor = Executors.newFixedThreadPool(6)) {
            var futures = IntStream.range(101, 125)
                    .mapToObj(id -> executor.submit(() -> account(jdbc, id, "Concurrent fixture", "STUDENT", true))).toList();
            for (var future : futures) future.get(15, TimeUnit.SECONDS);
        }
        assertEquals(24, jdbc.queryForObject("SELECT COUNT(DISTINCT public_id) FROM user_public_ids WHERE user_id BETWEEN 101 AND 124", Integer.class));
    }

    @Test
    void triggerRetriesAForcedCollisionAndPreservesTheIssuedIdAfterClosure() {
        String collision = jdbc.queryForObject("SELECT HEX(public_id) FROM user_public_ids WHERE user_id=20", String.class);
        assertTrue(collision.matches("[0-9A-F]{20}"));
        jdbc.execute("""
                CREATE TRIGGER fixture_id_collision BEFORE INSERT ON user_public_ids FOR EACH ROW
                BEGIN
                  IF NEW.user_id=91 AND @fixture_collision_seen IS NULL THEN
                    SET @fixture_collision_seen=1;
                    SET NEW.public_id=UNHEX('%s');
                  END IF;
                END
                """.formatted(collision));
        try {
            account(jdbc, 91, "Collision fixture", "STUDENT", true);
        } finally {
            jdbc.execute("DROP TRIGGER fixture_id_collision");
        }
        String issued = storedId(91);
        assertNotEquals(storedId(20), issued);
        jdbc.update("""
                UPDATE users SET status='DELETED', name='Deleted account', email=NULL, created_at=NULL,
                    auth_provider=NULL, password_hash=NULL, verified_email=NULL, email_verified_at=NULL,
                    email_verification_method=NULL, roommate_seeking=0, deleted_at=UTC_TIMESTAMP(3) WHERE id=91
                """);
        assertEquals(issued, storedId(91));
    }

    @Test
    void exactLookupHidesSelfBlockedRestrictedAndUnverifiedAccountsEvenForStaff() throws Exception {
        String crossGender = publicId(11).replace("-", "").toLowerCase(java.util.Locale.ROOT);
        mvc.perform(get(SEARCH).param("publicId", "  " + crossGender + "  ")).andExpect(status().isUnauthorized());
        mvc.perform(get(SEARCH).with(as(10)).param("publicId", "  " + crossGender + "  "))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].userId").value(11))
                .andExpect(jsonPath("$.items[0].email").doesNotExist()).andExpect(jsonPath("$.items[0].phone").doesNotExist())
                .andExpect(jsonPath("$.items[0].publicId").doesNotExist());
        mvc.perform(get(SEARCH).with(as(13)).param("publicId", publicId(11))).andExpect(status().isOk());
        for (int id : List.of(10, 14, 16, 17, 18, 19)) {
            mvc.perform(get(SEARCH).with(as(10)).param("publicId", storedId(id))).andExpect(status().isNotFound());
        }
        mvc.perform(get(SEARCH).with(as(13)).param("publicId", publicId(16))).andExpect(status().isNotFound());
        mvc.perform(get("/api/profiles/16").with(as(13)).param("view", "peer")).andExpect(status().isNotFound());
        mvc.perform(get("/api/profiles/11").with(as(13)).param("view", "peer"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.phone").doesNotExist());
        mvc.perform(get(SEARCH).with(as(10)).param("publicId", "ULK-0000-0000-0000-0000-0000"))
                .andExpect(status().isNotFound());
        mvc.perform(get(SEARCH).with(as(10)).param("publicId", "ULK-ABCD"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void socialSearchAndRoommateSearchApplyDifferentEligibilityAndLiteralKeywords() throws Exception {
        mvc.perform(get(SEARCH).with(as(10)).param("keyword", "Needle"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].userId").value(11));
        mvc.perform(get(SEARCH).with(as(13)).param("keyword", "needle 11"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].userId").value(11));
        mvc.perform(get(SEARCH).with(as(10)).param("keyword", "%_!!!"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/matches/feed").with(as(10)).param("keyword", "Needle 11"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/api/matches/feed").with(as(10)).param("keyword", "Needle 21"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].userId").value(21));
        mvc.perform(get("/api/matches/feed").with(as(10)).param("keyword", "Needle 21").param("campus", "Home campus"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void directoryPagesStableTiesAndStopsAtTheConfiguredWidth() throws Exception {
        for (long id = 301; id <= 314; id++) {
            account(jdbc, id, "Paging fixture", "STUDENT", true);
            jdbc.update("INSERT INTO profiles(user_id,campus,degree,year_of_study,gender,gender_preference) VALUES (?,'Other','Computing',2,'MALE','ANY')", id);
        }
        mvc.perform(get(SEARCH).with(as(20)).param("keyword", "paging fixture"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(12))
                .andExpect(jsonPath("$.items[11].userId").value(312)).andExpect(jsonPath("$.hasNext").value(true));
        mvc.perform(get(SEARCH).with(as(20)).param("keyword", "paging fixture").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].userId").value(313))
                .andExpect(jsonPath("$.items.length()").value(2)).andExpect(jsonPath("$.hasNext").value(false));
        mvc.perform(get(SEARCH).with(as(20)).param("keyword", "paging fixture").param("page", "20"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void repeatedIdProbesAreBoundedPerAccount() throws Exception {
        String missing = "ULK-0000-0000-0000-0000-0000";
        for (int i = 0; i < 30; i++) {
            mvc.perform(get(SEARCH).with(as(21)).param("publicId", missing)).andExpect(status().isNotFound());
        }
        mvc.perform(get(SEARCH).with(as(21)).param("publicId", missing)).andExpect(status().isTooManyRequests());
    }

    @Test
    void crossGenderFriendRequestUsesExistingPendingDeduplicationAndAcceptance() throws Exception {
        mvc.perform(post("/api/requests/11").with(as(10)).with(csrf()).contentType("application/json")
                .content("{\"purpose\":\"ROOMMATE\"}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/requests/10").with(as(10)).with(csrf()).contentType("application/json")
                .content("{\"purpose\":\"SOCIAL\"}")).andExpect(status().isBadRequest());
        var response = mvc.perform(post("/api/requests/11").with(as(10)).with(csrf()).contentType("application/json")
                .content("{\"purpose\":\"SOCIAL\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.purpose").value("SOCIAL")).andReturn().getResponse();
        long requestId = JSON.readTree(response.getContentAsString()).get("id").asLong();
        mvc.perform(post("/api/requests/11").with(as(10)).with(csrf()).contentType("application/json")
                .content("{\"purpose\":\"SOCIAL\"}")).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(requestId));
        mvc.perform(post("/api/requests/{id}/accept", requestId).with(as(11)).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED"));
        var pending = mvc.perform(post("/api/requests/11").with(as(13)).with(csrf()).contentType("application/json")
                .content("{\"purpose\":\"SOCIAL\"}")).andExpect(status().isOk()).andReturn().getResponse();
        long pendingId = JSON.readTree(pending.getContentAsString()).get("id").asLong();
        mvc.perform(post("/api/requests/{id}/reject", pendingId).with(as(11)).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
    }

    private String publicId(long id) throws Exception {
        var response = mvc.perform(get("/api/users/me/public-id").with(as(id))).andExpect(status().isOk()).andReturn().getResponse();
        String value = JSON.readTree(response.getContentAsString()).get("publicId").asString();
        assertTrue(value.matches(ID_PATTERN));
        return value;
    }

    private String storedId(long id) {
        String raw = jdbc.queryForObject("SELECT HEX(public_id) FROM user_public_ids WHERE user_id=?", String.class, id);
        return "ULK-" + String.join("-", raw.substring(0, 4), raw.substring(4, 8), raw.substring(8, 12),
                raw.substring(12, 16), raw.substring(16));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor as(long id) {
        return authentication(TestAccountSessions.local(id, email(id)));
    }

    private static String email(long id) { return "directory-" + id + "@example.invalid"; }

    private static int account(JdbcTemplate jdbc, long id, String name, String role, boolean verified) {
        return jdbc.update("""
                INSERT INTO users(id,email,name,role,status,auth_provider,password_hash,verified_email,
                    email_verified_at,email_verification_method)
                VALUES (?,?,?,?,'ACTIVE','LOCAL','synthetic-hash',?,IF(?,UTC_TIMESTAMP(3),NULL),?)
                """, id, email(id), name, role, verified ? email(id) : null, verified, verified ? "MAILBOX" : null);
    }
}

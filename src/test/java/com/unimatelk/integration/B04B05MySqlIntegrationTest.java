package com.unimatelk.integration;

import com.jayway.jsonpath.JsonPath;
import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.repo.ReportRepository;
import com.unimatelk.support.UploadTestSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.WebApplicationContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringBootTest
@ContextConfiguration(initializers = B04B05MySqlIntegrationTest.DisposableDatabaseGuard.class)
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class B04B05MySqlIntegrationTest {
    private static final String PASSWORD = "Synthetic-b04-password-1";
    private static final long APPROVED_ADMIN_ID = 9001L;
    private static Path tempUploadsDir;

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository users;
    @Autowired ReportRepository reports;
    @Autowired JdbcTemplate jdbc;

    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Long> createdRoomIds = new ArrayList<>();

    static class DisposableDatabaseGuard implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext applicationContext) {
            Map<String, Object> properties = new HashMap<>(B02MySqlIntegrationTest.validateDisposableConfig(System.getenv()));
            try {
                tempUploadsDir = Files.createTempDirectory("unimatelk-b04-uploads-");
            } catch (IOException e) {
                throw new IllegalStateException("Failed to create temporary uploads directory", e);
            }
            properties.put("app.uploads-dir", tempUploadsDir.toString());
            properties.put("app.approved-admin-account-ids", String.valueOf(APPROVED_ADMIN_ID));
            properties.put("app.recovery.enabled", false);
            properties.put("app.docs.enabled", false);
            properties.put("app.report-threshold", 3);
            applicationContext.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("b04b05-disposable-guard", properties));
        }
    }

    @AfterEach
    void cleanup() {
        createdRoomIds.forEach(id -> jdbc.update("delete from chat_rooms where id = ?", id));
        createdRoomIds.clear();
        createdUserIds.forEach(id -> jdbc.update("delete from users where id = ?", id));
        createdUserIds.clear();
    }

    @AfterAll
    static void removeTempUploads() throws IOException {
        if (tempUploadsDir != null && Files.exists(tempUploadsDir)) {
            try (var paths = Files.walk(tempUploadsDir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                    }
                });
            }
            tempUploadsDir = null;
        }
    }

    @Test
    void fullSafetyModerationAdminWorkflowAndProductionRestrictionsOnDisposableMySql() throws Exception {
        MockMvc mvc = webAppContextSetup(context).apply(springSecurity()).build();

        // 1. Authenticate synthetic student accounts, create profiles, preferences, and conversation
        String aliceEmail = "synthetic-alice-" + System.nanoTime() + "@example.invalid";
        String bobEmail = "synthetic-bob-" + System.nanoTime() + "@example.invalid";
        String carolEmail = "synthetic-carol-" + System.nanoTime() + "@example.invalid";
        String daveEmail = "synthetic-dave-" + System.nanoTime() + "@example.invalid";
        String eveEmail = "synthetic-eve-" + System.nanoTime() + "@example.invalid";

        MockHttpSession alice = signup(mvc, aliceEmail, "Synthetic Alice");
        MockHttpSession bob = signup(mvc, bobEmail, "Synthetic Bob");
        MockHttpSession carol = signup(mvc, carolEmail, "Synthetic Carol");
        MockHttpSession dave = signup(mvc, daveEmail, "Synthetic Dave");
        MockHttpSession eve = signup(mvc, eveEmail, "Synthetic Eve");

        long aliceId = userId(aliceEmail);
        long bobId = userId(bobEmail);

        for (MockHttpSession s : List.of(alice, bob)) {
            mvc.perform(put("/api/my/profile").session(s).with(csrf()).contentType(APPLICATION_JSON)
                            .content("{\"campus\":\"Colombo\",\"degree\":\"CS\",\"yearOfStudy\":2,\"gender\":\"FEMALE\",\"genderPreference\":\"ANY\"}"))
                    .andExpect(status().isOk());
            mvc.perform(put("/api/my/prefs").session(s).with(csrf()).contentType(APPLICATION_JSON)
                            .content("{\"sleepSchedule\":2,\"cleanliness\":4}"))
                    .andExpect(status().isOk());
        }

        MvcResult reqRes = mvc.perform(post("/api/requests/" + bobId).session(alice).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"purpose\":\"SOCIAL\"}"))
                .andExpect(status().isOk()).andReturn();
        long reqId = JsonPath.<Number>read(reqRes.getResponse().getContentAsString(), "$.id").longValue();
        mvc.perform(post("/api/requests/" + reqId + "/accept").session(bob).with(csrf())).andExpect(status().isOk());

        MvcResult roomsRes = mvc.perform(get("/api/chat/rooms").session(alice)).andExpect(status().isOk()).andReturn();
        long roomId = JsonPath.<Number>read(roomsRes.getResponse().getContentAsString(), "$[0].roomId").longValue();
        createdRoomIds.add(roomId);

        byte[] png = UploadTestSupport.image("png");
        MvcResult imgRes = mvc.perform(multipart("/api/chat/rooms/" + roomId + "/image")
                        .file(new MockMultipartFile("file", "photo.png", "image/png", png))
                        .session(alice).with(csrf()))
                .andExpect(status().isOk()).andReturn();
        String imgUrl = JsonPath.read(imgRes.getResponse().getContentAsString(), "$.attachmentUrl");

        // 2. Blocking denies chat, private media, and discovery; unblocking restores cleanly without recreating deleted rows
        mvc.perform(post("/api/safety/block/" + bobId).session(alice).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/api/safety/blocks").session(alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].blockedUserId").value(bobId));
        mvc.perform(get("/api/chat/rooms/" + roomId + "/messages").session(bob)).andExpect(status().isForbidden());
        mvc.perform(get(imgUrl).session(bob)).andExpect(status().isForbidden());
        mvc.perform(get("/api/matches/feed").session(alice))
                .andExpect(jsonPath("$.items[*].userId", not(hasItem((int) bobId))));

        mvc.perform(delete("/api/safety/block/" + bobId).session(alice).with(csrf())).andExpect(status().isOk());
        mvc.perform(get("/api/safety/blocks").session(alice)).andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        mvc.perform(get(imgUrl).session(bob)).andExpect(status().isOk());

        // 3. Concurrent threshold reporting (3 reporters -> 1 ModerationCase, bob becomes TEMP_BLOCKED with zero 500s)
        CountDownLatch ready = new CountDownLatch(3);
        CountDownLatch go = new CountDownLatch(1);
        List<MockHttpSession> reporters = List.of(carol, dave, eve);
        try (ExecutorService pool = Executors.newFixedThreadPool(3)) {
            List<Future<Integer>> statuses = new ArrayList<>();
            for (MockHttpSession reporter : reporters) {
                statuses.add(pool.submit(() -> {
                    ready.countDown();
                    assertTrue(go.await(5, TimeUnit.SECONDS));
                    return mvc.perform(post("/api/safety/report/" + bobId).session(reporter).with(csrf())
                                    .contentType(APPLICATION_JSON)
                                    .content("{\"reason\":\"Abusive conduct\",\"details\":\"Repeated spam\"}"))
                            .andReturn().getResponse().getStatus();
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            for (Future<Integer> f : statuses) {
                assertEquals(200, f.get(10, TimeUnit.SECONDS));
            }
        }
        assertEquals("TEMP_BLOCKED", users.findById(bobId).orElseThrow().getStatus());
        assertEquals(1, count("moderation_cases where reported_user_id = ? and status = 'OPEN'", bobId));

        // 4. Temp-blocked Bob cannot access protected operations; student & unapproved ADMIN cannot access /api/admin/**
        mvc.perform(get("/api/me").session(bob)).andExpect(status().isForbidden());
        mvc.perform(get(imgUrl).session(bob)).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/reports").session(alice)).andExpect(status().isForbidden());
        jdbc.update("update users set role = 'ADMIN' where id = ?", userId(carolEmail));
        mvc.perform(get("/api/admin/users").session(carol)).andExpect(status().isForbidden());

        // 5. Authenticate explicitly approved synthetic LOCAL ADMIN (9001L), review/ban, then restore ACTIVE
        String adminEmail = "synthetic-approved-admin-" + System.nanoTime() + "@example.invalid";
        String hash = new BCryptPasswordEncoder(4).encode(PASSWORD);
        Instant now = Instant.now();
        jdbc.update("""
                INSERT INTO users (id, email, name, role, status, auth_provider, password_hash, created_at, last_active_at)
                VALUES (?, ?, 'Approved Admin', 'ADMIN', 'ACTIVE', 'LOCAL', ?, ?, ?)
                """, APPROVED_ADMIN_ID, adminEmail, hash, Timestamp.from(now), Timestamp.from(now));
        createdUserIds.add(APPROVED_ADMIN_ID);

        MvcResult adminLogin = mvc.perform(post("/api/auth/login").with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(adminEmail, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        MockHttpSession adminSession = (MockHttpSession) adminLogin.getRequest().getSession(false);

        MvcResult listReports = mvc.perform(get("/api/admin/reports?status=OPEN").session(adminSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].details").value("Repeated spam"))
                .andReturn();
        long reportId = JsonPath.<Number>read(listReports.getResponse().getContentAsString(), "$.items[0].id").longValue();

        mvc.perform(post("/api/admin/reports/" + reportId + "/resolve").session(adminSession).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"action\":\"BAN\",\"note\":\"Confirmed abuse\"}"))
                .andExpect(status().isOk());

        assertEquals("BANNED", users.findById(bobId).orElseThrow().getStatus());
        assertEquals(1, count("moderation_cases where reported_user_id = ? and status = 'RESOLVED' and action = 'BAN'", bobId));
        mvc.perform(get("/api/me").session(bob)).andExpect(status().isForbidden());
        mvc.perform(get("/api/chat/rooms/" + roomId + "/messages").session(bob)).andExpect(status().isForbidden());

        // Restore Bob to ACTIVE
        mvc.perform(patch("/api/admin/users/" + bobId + "/status").session(adminSession).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/me").session(bob)).andExpect(status().isOk());
        mvc.perform(get(imgUrl).session(bob)).andExpect(status().isOk());

        // 6. Verify production endpoint exposure restrictions
        mvc.perform(get("/actuator/health")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
        mvc.perform(get("/actuator/flyway")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/info")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isUnauthorized());
    }

    private MockHttpSession signup(MockMvc mvc, String email, String name) throws Exception {
        MvcResult res = mvc.perform(post("/api/auth/signup").with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"name\":\"%s\",\"email\":\"%s\",\"password\":\"%s\"}".formatted(name, email, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        createdUserIds.add(userId(email));
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    private long userId(String email) {
        return users.findByEmail(email).orElseThrow().getId();
    }

    private int count(String fromWhere, long param) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM " + fromWhere, Integer.class, param);
        return n == null ? 0 : n;
    }
}

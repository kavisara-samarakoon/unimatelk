package com.unimatelk.integration;

import com.unimatelk.support.StaffMfaTestFixtures;
import com.jayway.jsonpath.JsonPath;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Report;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.repo.ModerationCaseRepository;
import com.unimatelk.repo.ReportRepository;
import com.unimatelk.support.UploadTestSupport;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.DataIntegrityViolationException;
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
@Import({B04B05MySqlIntegrationTest.ProbeConfiguration.class, StaffMfaTestFixtures.VerifiedFactors.class,
        StaffMfaTestFixtures.DisposableApprovals.class})
@ContextConfiguration(initializers = B04B05MySqlIntegrationTest.DisposableDatabaseGuard.class)
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class B04B05MySqlIntegrationTest {
    private static final String PASSWORD = "Synthetic-b04-password-1";
    private static final long APPROVED_ADMIN_ID = 9001L;
    private static final long SECOND_APPROVED_ADMIN_ID = 9002L;
    private static Path tempUploadsDir;

    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository users;
    @Autowired ReportRepository reports;
    @Autowired JdbcTemplate jdbc;
    @Autowired ResolutionProbe probe;
    @PersistenceContext EntityManager entityManager;

    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Long> createdRoomIds = new ArrayList<>();

    static class DisposableDatabaseGuard implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext applicationContext) {
            Map<String, Object> properties = new HashMap<>(B02MySqlIntegrationTest.validateDisposableConfig(System.getenv()));
            applicationContext.getEnvironment().addActiveProfile("local-migrate");
            try {
                tempUploadsDir = Files.createTempDirectory("unimatelk-b04-uploads-");
            } catch (IOException e) {
                throw new IllegalStateException("Failed to create temporary uploads directory", e);
            }
            properties.put("app.uploads-dir", tempUploadsDir.toString());
            properties.put("app.approved-admin-account-ids", APPROVED_ADMIN_ID + "," + SECOND_APPROVED_ADMIN_ID);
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
        createdUserIds.forEach(id -> jdbc.update("DELETE FROM user_notification WHERE recipient_id=? OR peer_id=?", id, id));
        createdUserIds.forEach(id -> jdbc.update("DELETE FROM user_public_ids WHERE user_id=?", id));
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
        mvc.perform(get("/api/me").session(bob)).andExpect(status().isUnauthorized());
        mvc.perform(get(imgUrl).session(bob)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/reports").session(alice)).andExpect(status().isForbidden());
        // 5. Authenticate explicitly approved synthetic LOCAL ADMIN (9001L), review/ban, then restore ACTIVE
        MockHttpSession adminSession = approvedAdmin(mvc, APPROVED_ADMIN_ID);
        mvc.perform(get("/api/admin/users/{id}", APPROVED_ADMIN_ID).session(adminSession)).andExpect(status().isOk())
                .andExpect(jsonPath("$.eligibleForAdminAccess").value(true));
        mvc.perform(patch("/api/admin/users/{id}/role", userId(carolEmail)).session(adminSession).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"role\":\"ADMIN\"}"))
                .andExpect(status().isForbidden());
        // An ordinary admin cannot grant membership. Seed an unapproved role independently.
        var unapprovedCarol = users.findByEmail(carolEmail).orElseThrow();
        assertEquals("STUDENT", unapprovedCarol.getRole());
        unapprovedCarol.changeRole("ADMIN");
        users.saveAndFlush(unapprovedCarol);
        mvc.perform(get("/api/admin/users").session(carol)).andExpect(status().isUnauthorized());
        var freshCarol = login(mvc, carolEmail);
        mvc.perform(get("/api/admin/users").session(freshCarol)).andExpect(status().isForbidden());
        mvc.perform(patch("/api/admin/users/{id}/status", bobId).session(freshCarol).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/me").session(bob)).andExpect(status().isUnauthorized());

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
        mvc.perform(get("/api/me").session(bob)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/chat/rooms/" + roomId + "/messages").session(bob)).andExpect(status().isUnauthorized());

        // Restore Bob to ACTIVE
        mvc.perform(patch("/api/admin/users/" + bobId + "/status").session(adminSession).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/me").session(bob)).andExpect(status().isUnauthorized());
        var freshBob = login(mvc, bobEmail);
        mvc.perform(get("/api/me").session(freshBob)).andExpect(status().isOk());
        mvc.perform(get(imgUrl).session(freshBob)).andExpect(status().isOk());

        // 6. Verify production endpoint exposure restrictions
        mvc.perform(get("/actuator/health")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
        mvc.perform(get("/actuator/flyway")).andExpect(status().isUnauthorized());
        mvc.perform(get("/actuator/info")).andExpect(status().isUnauthorized());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isUnauthorized());
    }

    @Test
    void competingModeratorsCanResolveTheSameReportOnlyOnce() throws Exception {
        MockMvc mvc = webAppContextSetup(context).apply(springSecurity()).build();
        MockHttpSession first = approvedAdmin(mvc, APPROVED_ADMIN_ID);
        MockHttpSession second = approvedAdmin(mvc, SECOND_APPROVED_ADMIN_ID);
        String reporterEmail = "resolution-reporter-" + System.nanoTime() + "@example.invalid";
        String targetEmail = "resolution-target-" + System.nanoTime() + "@example.invalid";
        MockHttpSession reporter = signup(mvc, reporterEmail, "Resolution reporter");
        signup(mvc, targetEmail, "Resolution target");
        long target = userId(targetEmail);
        long reportId = report(mvc, reporter, target);

        int firstStatus;
        int secondStatus;
        boolean secondReadBeforeFirstCommit;
        try (var pool = Executors.newFixedThreadPool(2)) {
            var winner = pool.submit(() -> resolveWithProbe(mvc, first, reportId, "BAN", "first decision", Side.FIRST));
            Future<Integer> competitor;
            try {
                await(probe.firstRead);
                competitor = pool.submit(() -> resolveWithProbe(mvc, second, reportId,
                        "TEMP_BLOCK", "second decision", Side.SECOND));
                await(probe.secondStarted);
                secondReadBeforeFirstCommit = probe.secondRead.await(2, TimeUnit.SECONDS);
                probe.releaseFirst.countDown();
                firstStatus = winner.get(10, TimeUnit.SECONDS);
            } finally {
                probe.releaseFirst.countDown();
                probe.releaseSecond.countDown();
            }
            secondStatus = competitor.get(10, TimeUnit.SECONDS);
        }

        Report resolved = reports.findById(reportId).orElseThrow();
        String account = users.findById(target).orElseThrow().getStatus();
        var history = jdbc.queryForList("""
                SELECT status, action, resolution_note, resolved_by_user_id, resolved_at
                FROM moderation_cases WHERE reported_user_id = ? ORDER BY id
                """, target);
        System.out.printf("QA02 F016 overlapRead=%s first=%d second=%d report=%s resolver=%d account=%s cases=%s%n",
                secondReadBeforeFirstCommit, firstStatus, secondStatus, resolved.getStatus(),
                resolved.getResolvedByUserId(), account, history);
        assertEquals(200, firstStatus);
        assertEquals(409, secondStatus);
        assertFalse(secondReadBeforeFirstCommit, "Competing read must wait for the report lock");
        assertEquals("RESOLVED", resolved.getStatus().name());
        assertEquals(APPROVED_ADMIN_ID, resolved.getResolvedByUserId());
        assertNotNull(resolved.getResolvedAt());
        assertEquals("BANNED", account);
        assertEquals(1, history.size());
        var entry = history.getFirst();
        assertEquals("RESOLVED", entry.get("status"));
        assertEquals("BAN", entry.get("action"));
        assertEquals("first decision", entry.get("resolution_note"));
        assertEquals(APPROVED_ADMIN_ID, ((Number) entry.get("resolved_by_user_id")).longValue());
        assertNotNull(entry.get("resolved_at"));
        assertEquals(409, resolve(mvc, first, reportId, "UNBLOCK", "repeat action"));
        assertEquals("BANNED", users.findById(target).orElseThrow().getStatus());
    }

    @Test
    void failedCaseWriteRollsBackReportAndAccountAndAllowsIndependentResolution() throws Exception {
        MockMvc mvc = webAppContextSetup(context).apply(springSecurity()).build();
        MockHttpSession admin = approvedAdmin(mvc, APPROVED_ADMIN_ID);
        String reporterEmail = "rollback-reporter-" + System.nanoTime() + "@example.invalid";
        String targetEmail = "rollback-target-" + System.nanoTime() + "@example.invalid";
        String otherEmail = "independent-target-" + System.nanoTime() + "@example.invalid";
        MockHttpSession reporter = signup(mvc, reporterEmail, "Rollback reporter");
        signup(mvc, targetEmail, "Rollback target");
        String unapprovedEmail = "unapproved-" + System.nanoTime() + "@example.invalid";
        MockHttpSession unapproved = signup(mvc, unapprovedEmail, "Unapproved staff");
        signup(mvc, otherEmail, "Independent target");
        long target = userId(targetEmail);
        long other = userId(otherEmail);
        long reportId = report(mvc, reporter, target);
        long independentId = report(mvc, reporter, other);

        assertEquals(403, resolve(mvc, reporter, reportId, "BAN", "student attempt"));
        jdbc.update("UPDATE users SET role='ADMIN' WHERE id=?", userId(unapprovedEmail));
        assertEquals(403, resolve(mvc, unapproved, reportId, "BAN", "unapproved role attempt"));
        probe.caseSaveFailure.set(() -> {
            entityManager.flush();
            throw new DataIntegrityViolationException("Synthetic case persistence failure after flush");
        });
        try {
            assertEquals(400, resolve(mvc, admin, reportId, "BAN", "must roll back"));
        } finally {
            probe.caseSaveFailure.remove();
        }
        var reopened = reports.findById(reportId).orElseThrow();
        assertEquals("OPEN", reopened.getStatus().name());
        assertNull(reopened.getResolvedAt());
        assertNull(reopened.getResolvedByUserId());
        assertEquals("ACTIVE", users.findById(target).orElseThrow().getStatus());
        assertEquals(0, count("moderation_cases where reported_user_id = ?", target));

        assertEquals(200, resolve(mvc, admin, independentId, "NO_ACTION", "independent report"));
        assertEquals(200, resolve(mvc, admin, reportId, "TEMP_BLOCK", "retried after rollback"));
        assertEquals("TEMP_BLOCKED", users.findById(target).orElseThrow().getStatus());
        assertEquals("ACTIVE", users.findById(other).orElseThrow().getStatus());
        assertEquals(1, count("moderation_cases where reported_user_id = ? and action = 'TEMP_BLOCK'", target));
        assertEquals(1, count("moderation_cases where reported_user_id = ? and action = 'NO_ACTION'", other));
        System.out.println("QA02 F016 rollback=OPEN/ACTIVE/zero cases, independent and retried resolutions=200");
    }

    private long report(MockMvc mvc, MockHttpSession reporter, long target) throws Exception {
        var result = mvc.perform(post("/api/safety/report/{id}", target).session(reporter).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"reason\":\"Synthetic resolution fixture\"}"))
                .andReturn();
        assertEquals(200, result.getResponse().getStatus(), result.getResponse().getContentAsString());
        return JsonPath.<Number>read(result.getResponse().getContentAsString(), "$.reportId").longValue();
    }

    private MockHttpSession approvedAdmin(MockMvc mvc, long id) throws Exception {
        String email = "synthetic-approved-admin-" + id + "-" + System.nanoTime() + "@example.invalid";
        String hash = new BCryptPasswordEncoder(4).encode(PASSWORD);
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                INSERT INTO users (id, email, name, role, status, auth_provider, password_hash, created_at, last_active_at,
                    verified_email, email_verified_at, email_verification_method)
                VALUES (?, ?, 'Approved Admin', 'ADMIN', 'ACTIVE', 'LOCAL', ?, ?, ?, ?, ?, 'MAILBOX')
                """, id, email, hash, now, now, email, now);
        createdUserIds.add(id);
        return login(mvc, email);
    }

    private MockHttpSession login(MockMvc mvc, String email) throws Exception {
        var result = mvc.perform(post("/api/auth/login").with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private int resolveWithProbe(MockMvc mvc, MockHttpSession admin, long reportId,
                                 String action, String note, Side side) throws Exception {
        probe.side.set(side);
        try {
            return resolve(mvc, admin, reportId, action, note);
        } finally {
            probe.side.remove();
        }
    }

    private int resolve(MockMvc mvc, MockHttpSession admin, long reportId, String action, String note) throws Exception {
        return mvc.perform(post("/api/admin/reports/{id}/resolve", reportId).session(admin).with(csrf())
                        .contentType(APPLICATION_JSON)
                        .content("{\"action\":\"%s\",\"note\":\"%s\"}".formatted(action, note)))
                .andReturn().getResponse().getStatus();
    }

    private enum Side { FIRST, SECOND }

    @TestConfiguration(proxyBeanMethods = false)
    static class ProbeConfiguration {
        @Bean
        static ResolutionProbe resolutionProbe() {
            return new ResolutionProbe();
        }
    }

    // Coordinates two real repository reads without substituting database results.
    static class ResolutionProbe implements BeanPostProcessor {
        private final ThreadLocal<Side> side = new ThreadLocal<>();
        private final ThreadLocal<Runnable> caseSaveFailure = new ThreadLocal<>();
        private final CountDownLatch firstRead = new CountDownLatch(1);
        private final CountDownLatch secondStarted = new CountDownLatch(1);
        private final CountDownLatch secondRead = new CountDownLatch(1);
        private final CountDownLatch releaseFirst = new CountDownLatch(1);
        private final CountDownLatch releaseSecond = new CountDownLatch(1);

        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
            if (bean instanceof ReportRepository) {
                return intercept(bean, ReportRepository.class, call -> {
                    Side actor = side.get();
                    String method = call.getMethod().getName();
                    // A competing resolution can now wait on the account before reaching the report read.
                    if (actor == Side.SECOND && "findReportedAccountId".equals(method)) secondStarted.countDown();
                    if (actor == null || !Set.of("findById", "findByIdForUpdate").contains(method)) return call.proceed();
                    if (actor == Side.SECOND) secondStarted.countDown();
                    Object result = call.proceed();
                    if (actor == Side.FIRST) {
                        firstRead.countDown();
                        await(releaseFirst);
                    } else {
                        secondRead.countDown();
                        await(releaseSecond);
                    }
                    return result;
                });
            }
            if (bean instanceof ModerationCaseRepository) {
                return intercept(bean, ModerationCaseRepository.class, call -> {
                    Runnable failure = caseSaveFailure.get();
                    if (failure != null && "save".equals(call.getMethod().getName())) failure.run();
                    return call.proceed();
                });
            }
            return bean;
        }

        private static Object intercept(Object bean, Class<?> contract, MethodInterceptor advice) {
            var proxy = new ProxyFactory(bean);
            proxy.setInterfaces(contract);
            proxy.addAdvice(advice);
            return proxy.getProxy();
        }
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(10, TimeUnit.SECONDS), "Timed out waiting for the synthetic resolution probe");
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

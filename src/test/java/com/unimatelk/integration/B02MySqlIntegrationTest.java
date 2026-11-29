package com.unimatelk.integration;

import com.jayway.jsonpath.JsonPath;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Block;
import com.unimatelk.domain.MatchRequest;
import com.unimatelk.domain.Preference;
import com.unimatelk.domain.Profile;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.repo.BlockRepository;
import com.unimatelk.repo.MatchRequestRepository;
import com.unimatelk.repo.PreferenceRepository;
import com.unimatelk.repo.ProfileRepository;
import com.unimatelk.service.PreferenceService;
import com.unimatelk.service.ProfileService;
import com.unimatelk.support.UploadTestSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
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
@ContextConfiguration(initializers = B02MySqlIntegrationTest.DisposableDatabaseGuard.class)
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
class B02MySqlIntegrationTest {
    private static final String PASSWORD = "Synthetic-b02-password-1";
    private static Path tempUploadsDir;

    @Autowired WebApplicationContext context;
    @Autowired Environment environment;
    @Autowired AppUserRepository users;
    @Autowired ProfileRepository profiles;
    @Autowired PreferenceRepository prefs;
    @Autowired BlockRepository blocks;
    @Autowired MatchRequestRepository matchRequests;
    @Autowired ProfileService profileService;
    @Autowired PreferenceService preferenceService;
    @Autowired PlatformTransactionManager txManager;
    @Autowired JdbcTemplate jdbc;

    private MockMvc mvc;
    private final List<String> createdEmails = new ArrayList<>();

    static class DisposableDatabaseGuard implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext applicationContext) {
            Map<String, Object> properties = new HashMap<>(validateDisposableConfig(System.getenv()));
            try {
                tempUploadsDir = Files.createTempDirectory("unimatelk-b02-uploads-");
                properties.put("app.uploads-dir", tempUploadsDir.toString());
            } catch (IOException e) {
                throw new IllegalStateException("Failed to create temporary uploads directory for isolated test", e);
            }
            applicationContext.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("disposable-mysql-test-guard", properties));
        }
    }

    static Map<String, Object> validateDisposableConfig(Map<String, String> env) {
        if (!"true".equals(env.get("UNIMATELK_DISPOSABLE_MYSQL_TEST"))) {
            throw new IllegalStateException("Refusing to initialize context without UNIMATELK_DISPOSABLE_MYSQL_TEST=true");
        }
        String url = env.get("UNIMATELK_TEST_DB_URL");
        String username = env.get("UNIMATELK_TEST_DB_USERNAME");
        String password = env.get("UNIMATELK_TEST_DB_PASSWORD");
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("Refusing to initialize context without explicit UNIMATELK_TEST_DB_URL");
        }
        if (username == null || username.isBlank()
                || "root".equalsIgnoreCase(username)
                || "unimatelk_app".equalsIgnoreCase(username)) {
            throw new IllegalStateException("Refusing to initialize context without synthetic non-owner UNIMATELK_TEST_DB_USERNAME");
        }
        if (password == null || password.isBlank()) {
            throw new IllegalStateException("Refusing to initialize context without synthetic UNIMATELK_TEST_DB_PASSWORD");
        }
        URI jdbcUri = URI.create(url.replaceFirst("^jdbc:", ""));
        if (!"mysql".equalsIgnoreCase(jdbcUri.getScheme())) {
            throw new IllegalStateException("Expected mysql JDBC URI in UNIMATELK_TEST_DB_URL");
        }
        String host = jdbcUri.getHost();
        int port = jdbcUri.getPort();
        if (!"127.0.0.1".equals(host) && !"localhost".equalsIgnoreCase(host)) {
            throw new IllegalStateException("Refusing non-local database host: " + host);
        }
        if (port <= 0 || port == 3306) {
            throw new IllegalStateException("Refusing missing or default MySQL port 3306: " + port);
        }
        String rawPath = jdbcUri.getPath();
        String schema = rawPath == null ? "" : rawPath.replaceFirst("^/", "");
        if (schema.isBlank() || "unimatelk".equalsIgnoreCase(schema)
                || !schema.toLowerCase(Locale.ROOT).contains("disposable")) {
            throw new IllegalStateException("Refusing non-disposable schema: '" + schema + "'");
        }
        return Map.of(
                "spring.datasource.url", url,
                "spring.datasource.username", username,
                "spring.datasource.password", password,
                "spring.jpa.hibernate.ddl-auto", "validate"
        );
    }

    @BeforeEach
    void setup() {
        String activeUrl = environment.getProperty("spring.datasource.url", "");
        assertEquals(System.getenv("UNIMATELK_TEST_DB_URL"), activeUrl);
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
    }

    @AfterEach
    void cleanup() {
        for (String email : createdEmails) {
            users.findByEmail(email).ifPresent(users::delete);
        }
        createdEmails.clear();
    }

    @AfterAll
    static void cleanupUploadsDir() throws IOException {
        if (tempUploadsDir != null && Files.exists(tempUploadsDir)) {
            try (var walk = Files.walk(tempUploadsDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(path -> {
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
    void endToEndProfilePreferenceDiscoveryPrivacyAndPersistenceWithStrictMySqlSchema() throws Exception {
        // Anonymous callers are rejected
        mvc.perform(get("/api/my/profile")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/my/prefs").with(csrf()).contentType(APPLICATION_JSON).content("{\"sleepSchedule\":3}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/matches/feed")).andExpect(status().isUnauthorized());

        String emailA = "synthetic-a-" + System.nanoTime() + "@example.invalid";
        String emailB = "synthetic-b-" + System.nanoTime() + "@example.invalid";
        String emailBanned = "synthetic-banned-" + System.nanoTime() + "@example.invalid";
        String emailBlocked = "synthetic-blocked-" + System.nanoTime() + "@example.invalid";

        MockHttpSession sessionA = signupAndLogin(emailA, "Synthetic Student A");
        MockHttpSession sessionB = signupAndLogin(emailB, "Synthetic Student B");
        signupAndLogin(emailBanned, "Synthetic Banned");
        signupAndLogin(emailBlocked, "Synthetic Blocked");

        AppUser userA = users.findByEmail(emailA).orElseThrow();
        AppUser userB = users.findByEmail(emailB).orElseThrow();
        AppUser blocked = users.findByEmail(emailBlocked).orElseThrow();

        // Profile creation & update on both /api/my/profile and /api/profile/me
        mvc.perform(put("/api/my/profile").session(sessionA).with(csrf()).contentType(APPLICATION_JSON)
                        .content("""
                                {
                                  "name":"Updated Student A",
                                  "campus":"Moratuwa",
                                  "faculty":"Engineering",
                                  "degree":"Computer Science",
                                  "yearOfStudy":2,
                                  "gender":"MALE",
                                  "genderPreference":"ANY",
                                  "moveInMonth":"2026-07",
                                  "bio":"Early riser and tidy",
                                  "phone":"0771112233",
                                  "facebookUrl":"https://facebook.com/a",
                                  "instagramUrl":"https://instagram.com/a",
                                  "contactVisible":true
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Updated Student A"))
                .andExpect(jsonPath("$.gender").value("MALE"))
                .andExpect(jsonPath("$.moveInMonth").value("2026-07"));

        mvc.perform(put("/api/profile/me").session(sessionB).with(csrf()).contentType(APPLICATION_JSON)
                        .content("""
                                {
                                  "campus":"Moratuwa",
                                  "degree":"Computer Science",
                                  "yearOfStudy":2,
                                  "gender":"MALE",
                                  "genderPreference":"ANY",
                                  "bio":"Quiet roommate",
                                  "phone":"0779998877"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.campus").value("Moratuwa"));

        // Invalid profile update rejected without modifying persisted DB values
        mvc.perform(put("/api/my/profile").session(sessionA).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"campus\":\"Other\",\"yearOfStudy\":0}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/my/profile").session(sessionA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.campus").value("Moratuwa"))
                .andExpect(jsonPath("$.yearOfStudy").value(2));

        // Preference creation, persistence, and zero-partial-update on out-of-range rejection
        mvc.perform(put("/api/my/prefs").session(sessionA).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"sleepSchedule\":2,\"cleanliness\":5,\"noiseTolerance\":2,\"guests\":2,\"smokingOk\":false,\"drinkingOk\":false,\"introvert\":4}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sleepSchedule").value(2));

        mvc.perform(put("/api/preferences/me").session(sessionB).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"sleepSchedule\":2,\"cleanliness\":5,\"noiseTolerance\":2,\"guests\":2,\"smokingOk\":false,\"drinkingOk\":false,\"introvert\":4}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cleanliness").value(5));

        // Invalid out-of-range preference must reject and leave sleepSchedule=2 untouched
        mvc.perform(put("/api/my/prefs").session(sessionA).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"sleepSchedule\":5,\"cleanliness\":6}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/my/prefs").session(sessionA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sleepSchedule").value(2))
                .andExpect(jsonPath("$.cleanliness").value(5));

        // Ensure banned and blocked accounts also have profiles in same campus
        var bannedSession = login(emailBanned);
        mvc.perform(put("/api/profile/me").session(bannedSession).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"campus\":\"Moratuwa\",\"degree\":\"CS\",\"yearOfStudy\":2,\"gender\":\"MALE\",\"genderPreference\":\"ANY\"}"))
                .andExpect(status().isOk());
        AppUser banned = users.findByEmail(emailBanned).orElseThrow();
        banned.setStatus("BANNED");
        users.save(banned);

        var blockedSession = login(emailBlocked);
        mvc.perform(put("/api/profile/me").session(blockedSession).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"campus\":\"Moratuwa\",\"degree\":\"CS\",\"yearOfStudy\":2,\"gender\":\"MALE\",\"genderPreference\":\"ANY\"}"))
                .andExpect(status().isOk());
        Block block = new Block();
        block.setBlocker(userA);
        block.setBlocked(blocked);
        block.setCreatedAt(Instant.now());
        blocks.save(block);

        // Discovery & compatibility: A sees B (100%), excludes self, banned, and blocked
        mvc.perform(get("/api/matches/feed").session(sessionA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].userId", hasItem(userB.getId().intValue())))
                .andExpect(jsonPath("$.items[*].userId", not(hasItem(userA.getId().intValue()))))
                .andExpect(jsonPath("$.items[*].userId", not(hasItem(banned.getId().intValue()))))
                .andExpect(jsonPath("$.items[*].userId", not(hasItem(blocked.getId().intValue()))))
                .andExpect(jsonPath("$.items[0].matchPercent").value(100));

        mvc.perform(get("/api/matches/explain/" + userB.getId()).session(sessionA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matchPercent").value(100));

        mvc.perform(get("/api/matches/explain/" + blocked.getId()).session(sessionA))
                .andExpect(status().isBadRequest());

        // Privacy: A sees B's public profile WITHOUT private contact fields before matching
        mvc.perform(get("/api/profiles/" + userB.getId()).session(sessionA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(false))
                .andExpect(jsonPath("$.phone").doesNotExist());

        // Even with an ACCEPTED match, B's contact details stay suppressed when contactVisible=false
        MatchRequest req = new MatchRequest();
        req.setFromUser(userA);
        req.setToUser(userB);
        req.setStatus("ACCEPTED");
        matchRequests.save(req);

        mvc.perform(get("/api/profiles/" + userB.getId()).session(sessionA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(false))
                .andExpect(jsonPath("$.phone").doesNotExist());

        // Enabling contactVisible on B exposes B's contact details to accepted match A,
        // and disabling it again immediately re-hides them.
        mvc.perform(put("/api/my/profile").session(sessionB).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"campus\":\"Moratuwa\",\"degree\":\"Computer Science\",\"yearOfStudy\":2,\"gender\":\"MALE\",\"genderPreference\":\"ANY\",\"bio\":\"Quiet roommate\",\"phone\":\"0779998877\",\"contactVisible\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(true));

        mvc.perform(get("/api/profiles/" + userB.getId()).session(sessionA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(true))
                .andExpect(jsonPath("$.phone").value("0779998877"));

        mvc.perform(put("/api/my/profile").session(sessionB).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"campus\":\"Moratuwa\",\"degree\":\"Computer Science\",\"yearOfStudy\":2,\"gender\":\"MALE\",\"genderPreference\":\"ANY\",\"bio\":\"Quiet roommate\",\"phone\":\"0779998877\",\"contactVisible\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(false));

        mvc.perform(get("/api/profiles/" + userB.getId()).session(sessionA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contactVisible").value(false))
                .andExpect(jsonPath("$.phone").doesNotExist());

        // Banned and blocked users cannot be retrieved via /api/profiles/{id} or /api/users/{id}
        mvc.perform(get("/api/profiles/" + banned.getId()).session(sessionA)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/profiles/" + blocked.getId()).session(sessionA)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/users/" + banned.getId()).session(sessionA)).andExpect(status().isNotFound());
        mvc.perform(get("/api/users/" + blocked.getId()).session(sessionA)).andExpect(status().isNotFound());

        // Verify persisted entities directly in MySQL
        assertEquals(2, prefs.findByUser(userA).orElseThrow().getSleepSchedule());
        assertEquals("2026-07", profiles.findByUserId(userA.getId()).orElseThrow().getMoveInMonth());
    }

    @Test
    void outerRepeatableReadTransactionRecoversWhenCompetingTransactionCommitsFirst() throws Exception {
        String email = "synthetic-rr-" + System.nanoTime() + "@example.invalid";
        signupAndLogin(email, "Repeatable Read Student");
        AppUser target = users.findByEmail(email).orElseThrow();

        CountDownLatch outerReadDone = new CountDownLatch(1);
        CountDownLatch competingCommitted = new CountDownLatch(1);
        TransactionTemplate outerTx = new TransactionTemplate(txManager);
        outerTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        TransactionTemplate competingTx = new TransactionTemplate(txManager);
        competingTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<long[]> competitor = executor.submit(() -> {
                assertTrue(outerReadDone.await(10, TimeUnit.SECONDS));
                long[] ids = competingTx.execute(status -> {
                    Profile p = profileService.getOrCreate(target);
                    Preference pref = preferenceService.getOrCreate(target);
                    return new long[]{p.getId(), pref.getId()};
                });
                competingCommitted.countDown();
                return ids;
            });

            long[] outerIds = outerTx.execute(status -> {
                // Establish REPEATABLE READ consistent snapshot before competing commit
                assertTrue(profiles.findByUser(target).isEmpty());
                assertTrue(prefs.findByUser(target).isEmpty());
                outerReadDone.countDown();
                try {
                    assertTrue(competingCommitted.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }

                // Plain reads still observe empty stale snapshot in REPEATABLE READ;
                // getOrCreate must lock/current-read the committed row without failing or rolling back.
                Profile p = profileService.getOrCreate(target);
                p.setBio("Updated safely after concurrent insert");
                profileService.save(p);

                Preference pref = preferenceService.getOrCreate(target);
                pref.setSleepSchedule(4);
                preferenceService.save(pref);

                assertFalse(status.isRollbackOnly());
                return new long[]{p.getId(), pref.getId()};
            });

            long[] competitorIds = competitor.get(10, TimeUnit.SECONDS);
            assertArrayEquals(competitorIds, outerIds);
        }

        assertEquals(1, countRows("profiles", target.getId()));
        assertEquals(1, countRows("preferences", target.getId()));
        assertEquals("Updated safely after concurrent insert", profiles.findByUser(target).orElseThrow().getBio());
        assertEquals(4, prefs.findByUser(target).orElseThrow().getSleepSchedule());
    }

    @Test
    void boundedConcurrencyProfilePreferenceAndUploadCreateSingleRowWithoutDeadlockOrPoolExhaustion() throws Exception {
        String email = "synthetic-conc-" + System.nanoTime() + "@example.invalid";
        MockHttpSession session = signupAndLogin(email, "Concurrent Student");
        AppUser target = users.findByEmail(email).orElseThrow();

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        byte[] png = UploadTestSupport.image("png");

        List<Future<String>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                results.add(pool.submit(() -> {
                    ready.countDown();
                    assertTrue(go.await(10, TimeUnit.SECONDS));
                    if (idx % 4 == 0) {
                        MockMultipartFile file = new MockMultipartFile("file", "avatar.png", "image/png", png);
                        MvcResult res = mvc.perform(multipart("/api/profile/me/profile-photo")
                                        .file(file).session(session).with(csrf()))
                                .andExpect(status().isOk()).andReturn();
                        return JsonPath.read(res.getResponse().getContentAsString(), "$.url");
                    } else if (idx % 4 == 1) {
                        MockMultipartFile file = new MockMultipartFile("file", "cover.png", "image/png", png);
                        MvcResult res = mvc.perform(multipart("/api/profile/me/cover-photo")
                                        .file(file).session(session).with(csrf()))
                                .andExpect(status().isOk()).andReturn();
                        return JsonPath.read(res.getResponse().getContentAsString(), "$.url");
                    } else if (idx % 4 == 2) {
                        Profile p = profileService.getOrCreate(target);
                        return "profile:" + p.getId();
                    } else {
                        Preference pref = preferenceService.getOrCreate(target);
                        return "pref:" + pref.getId();
                    }
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            go.countDown();

            for (Future<String> future : results) {
                assertNotNull(future.get(15, TimeUnit.SECONDS));
            }
        }

        assertEquals(1, countRows("profiles", target.getId()));
        assertEquals(1, countRows("preferences", target.getId()));

        Profile saved = profiles.findByUser(target).orElseThrow();
        assertNotNull(saved.getProfilePhotoPath());
        assertNotNull(saved.getCoverPhotoPath());
        mvc.perform(get(saved.getProfilePhotoPath()).session(session)).andExpect(status().isOk());
        mvc.perform(get(saved.getCoverPhotoPath()).session(session)).andExpect(status().isOk());
    }

    private int countRows(String table, Long userId) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE user_id = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }

    private MockHttpSession signupAndLogin(String email, String name) throws Exception {
        createdEmails.add(email);
        MvcResult result = mvc.perform(post("/api/auth/signup").with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"name\":\"%s\",\"email\":\"%s\",\"password\":\"%s\"}"
                                .formatted(name, email, PASSWORD)))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private MockHttpSession login(String email) throws Exception {
        MvcResult result = mvc.perform(post("/api/auth/login").with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD)))
                .andExpect(status().isOk())
                .andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }
}

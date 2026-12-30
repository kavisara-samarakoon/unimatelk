package com.unimatelk.integration;

import com.jayway.jsonpath.JsonPath;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Block;
import com.unimatelk.domain.ConnectionPurpose;
import com.unimatelk.domain.MatchRequest;
import com.unimatelk.domain.Preference;
import com.unimatelk.domain.Profile;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.repo.BlockRepository;
import com.unimatelk.repo.MatchRequestRepository;
import com.unimatelk.repo.PreferenceRepository;
import com.unimatelk.repo.ProfileRepository;
import com.unimatelk.service.MatchRequestService;
import com.unimatelk.service.PreferenceService;
import com.unimatelk.service.ProfilePhotoService;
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
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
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
public class B02MySqlIntegrationTest {
    private static final String PASSWORD = "Synthetic-b02-password-1";
    private static Path tempUploadsDir;

    @Autowired WebApplicationContext context;
    @Autowired Environment environment;
    @Autowired AppUserRepository users;
    @Autowired ProfileRepository profiles;
    @Autowired PreferenceRepository prefs;
    @Autowired BlockRepository blocks;
    @Autowired MatchRequestRepository matchRequests;
    @Autowired MatchRequestService matchRequestService;
    @Autowired ProfileService profileService;
    @Autowired ProfilePhotoService photos;
    @Autowired PreferenceService preferenceService;
    @Autowired PlatformTransactionManager txManager;
    @Autowired JdbcTemplate jdbc;

    private MockMvc mvc;
    private final List<String> createdEmails = new ArrayList<>();

    public static class DisposableDatabaseGuard implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext applicationContext) {
            Map<String, Object> properties = new HashMap<>(validateDisposableConfig(System.getenv()));
            applicationContext.getEnvironment().addActiveProfile("local-migrate");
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
        if (!"mysql".equalsIgnoreCase(jdbcUri.getScheme()) || jdbcUri.getUserInfo() != null
                || jdbcUri.getRawQuery() != null || jdbcUri.getFragment() != null) {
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
        if (!schema.matches("[a-zA-Z0-9_]+") || !schema.equals(jdbcUri.getRawPath().substring(1))
                || "unimatelk".equalsIgnoreCase(schema)
                || !schema.toLowerCase(Locale.ROOT).contains("disposable")) {
            throw new IllegalStateException("Refusing non-disposable schema: '" + schema + "'");
        }
        return Map.of(
                "spring.datasource.url", url,
                "spring.datasource.username", username,
                "spring.datasource.password", password,
                "spring.jpa.hibernate.ddl-auto", "validate",
                "spring.flyway.enabled", true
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
            users.findByEmail(email).ifPresent(account -> {
                jdbc.update("DELETE FROM user_notification WHERE recipient_id=? OR peer_id=?", account.getId(), account.getId());
                jdbc.update("DELETE FROM user_public_ids WHERE user_id=?", account.getId());
                users.delete(account);
            });
        }
        createdEmails.clear();
    }

    @AfterAll
    public static void cleanupUploadsDir() throws IOException {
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
        MatchRequest req = new MatchRequest(userA, userB, ConnectionPurpose.SOCIAL);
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

    @Test
    void photoRemovalChecksOwnershipCsrfAndCurrentReferencesOnLegacyAndCanonicalRoutes() throws Exception {
        var owner = roommateStudent("photo-owner", "MALE", "ANY");
        var peer = roommateStudent("photo-peer", "MALE", "ANY");
        String portrait = uploadPhoto(owner, "/api/my/profile/photo");
        String cover = uploadPhoto(owner, "/api/profile/me/cover-photo");
        String peerCover = uploadPhoto(peer, "/api/profile/me/cover-photo");

        for (String field : List.of("profile", "cover")) {
            String endpoint = "/api/profile/me/" + field + "-photo";
            String url = field.equals("cover") ? cover : portrait;
            mvc.perform(delete(endpoint).with(csrf())).andExpect(status().isUnauthorized());
            mvc.perform(delete(endpoint).session(owner.session())).andExpect(status().isForbidden());
            mvc.perform(delete(endpoint).session(owner.session()).with(csrf().useInvalidToken()))
                    .andExpect(status().isForbidden());
            mvc.perform(delete(endpoint + "/{userId}", owner.id()).session(peer.session()).with(csrf()))
                    .andExpect(status().isNotFound());
            mvc.perform(delete(endpoint).session(peer.session()).with(csrf()).header("If-Match", tag(url)))
                    .andExpect(status().isPreconditionFailed());
            mvc.perform(get(url).session(peer.session())).andExpect(status().isOk())
                    .andExpect(header().string("Cache-Control", "no-store"));
        }
        mvc.perform(get(peerCover).session(peer.session())).andExpect(status().isOk());
        mvc.perform(delete("/api/profile/me/profile-photo").session(peer.session()).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/safety/block/{id}", peer.id()).session(owner.session()).with(csrf())).andExpect(status().isOk());
        mvc.perform(post("/api/safety/block/{id}", owner.id()).session(peer.session()).with(csrf())).andExpect(status().isOk());
        mvc.perform(delete("/api/safety/block/{id}", peer.id()).session(owner.session()).with(csrf())).andExpect(status().isOk());
        mvc.perform(get(cover).session(peer.session())).andExpect(status().isNotFound());
        mvc.perform(delete("/api/safety/block/{id}", owner.id()).session(peer.session()).with(csrf())).andExpect(status().isOk());
        mvc.perform(get(cover).session(peer.session())).andExpect(status().isOk());

        jdbc.update("UPDATE users SET status = 'BANNED' WHERE id = ?", owner.id());
        try {
            for (String field : List.of("profile", "cover")) {
                String endpoint = "/api/profile/me/" + field + "-photo";
                mvc.perform(delete(endpoint).session(owner.session()).with(csrf())).andExpect(status().isForbidden());
            }
        } finally {
            jdbc.update("UPDATE users SET status = 'ACTIVE' WHERE id = ?", owner.id());
        }
        mvc.perform(delete("/api/profile/me/profile-photo").session(owner.session()).with(csrf())
                        .header("If-Match", tag(portrait))).andExpect(status().isNoContent());
        mvc.perform(get("/api/me").session(login(createdEmails.getFirst())))
                .andExpect(jsonPath("$.picture").value(nullValue()));
        mvc.perform(get("/api/my/profile").session(owner.session())).andExpect(jsonPath("$.hasOwnPortrait").value(false))
                .andExpect(jsonPath("$.coverPhotoPath").value(cover)).andExpect(jsonPath("$.degree").value("Computing"));
        mvc.perform(get(portrait).session(owner.session())).andExpect(status().isNotFound());
        mvc.perform(get(portrait).session(peer.session())).andExpect(status().isNotFound());

        String replacement = uploadPhoto(owner, "/api/profile/me/profile-photo");
        mvc.perform(delete("/api/profile/me/cover-photo").session(owner.session()).with(csrf())
                        .header("If-Match", tag(cover))).andExpect(status().isNoContent());
        mvc.perform(head(cover).session(owner.session())).andExpect(status().isNotFound())
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(replacement).session(owner.session())).andExpect(status().isOk());
        mvc.perform(delete("/api/profile/me/cover-photo").session(owner.session()).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/profile/me/cover-photo").session(owner.session()).with(csrf()).header("If-Match", tag(cover)))
                .andExpect(status().isPreconditionFailed());
        assertTrue(Files.exists(tempUploadsDir.resolve(cover.substring("/uploads/".length()))));
        assertTrue(Files.exists(tempUploadsDir.resolve(portrait.substring("/uploads/".length()))));
    }

    @Test
    void photoRemovalPreservesExternalAvatarAndAnImageReferencedByAnotherField() throws Exception {
        var owner = roommateStudent("photo-shared", "MALE", "ANY");
        String portrait = uploadPhoto(owner, "/api/profile/me/profile-photo");
        String unrelatedAvatar = uploadPhoto(owner, "/api/profile/me/cover-photo");
        jdbc.update("UPDATE users SET picture_url = ? WHERE id = ?", unrelatedAvatar, owner.id());
        mvc.perform(delete("/api/profile/me/cover-photo").session(owner.session()).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get(unrelatedAvatar).session(owner.session())).andExpect(status().isOk());
        mvc.perform(get(portrait).session(owner.session())).andExpect(status().isOk());
        mvc.perform(delete("/api/profile/me/profile-photo").session(owner.session()).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/me").session(owner.session())).andExpect(jsonPath("$.picture").value(unrelatedAvatar));
        mvc.perform(get(unrelatedAvatar).session(owner.session())).andExpect(status().isOk());
        mvc.perform(get(portrait).session(owner.session())).andExpect(status().isNotFound());

        String external = "https://example.invalid/avatar.png";
        String replacement = uploadPhoto(owner, "/api/profile/me/profile-photo");
        jdbc.update("UPDATE users SET picture_url = ? WHERE id = ?", external, owner.id());
        mvc.perform(delete("/api/profile/me/profile-photo").session(owner.session()).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/my/profile").session(owner.session()))
                .andExpect(jsonPath("$.hasOwnPortrait").value(false))
                .andExpect(jsonPath("$.profilePhotoPath").value(external));
        mvc.perform(get(replacement).session(owner.session())).andExpect(status().isNotFound());
    }

    @Test
    void failedPhotoPersistenceRollsBackBothPortraitReferencesAndPreservesMedia() throws Exception {
        var owner = roommateStudent("photo-rollback", "MALE", "ANY");
        String portrait = uploadPhoto(owner, "/api/my/profile/photo");
        String cover = uploadPhoto(owner, "/api/profile/me/cover-photo");
        AppUser requester = users.findById(owner.id()).orElseThrow();
        jdbc.execute("""
                CREATE TRIGGER qa02b_fail_photo_update BEFORE UPDATE ON profiles FOR EACH ROW
                SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Synthetic QA photo write failure'
                """);
        try {
            assertThrows(DataAccessException.class, () -> photos.removePortrait(requester, tag(portrait)));
            assertThrows(DataAccessException.class, () -> photos.removeCover(requester, tag(cover)));
        } finally {
            jdbc.execute("DROP TRIGGER qa02b_fail_photo_update");
        }
        mvc.perform(get("/api/me").session(owner.session())).andExpect(jsonPath("$.picture").value(portrait));
        mvc.perform(get("/api/my/profile").session(owner.session()))
                .andExpect(jsonPath("$.profilePhotoPath").value(portrait))
                .andExpect(jsonPath("$.coverPhotoPath").value(cover));
        mvc.perform(get(portrait).session(owner.session())).andExpect(status().isOk());
        mvc.perform(get(cover).session(owner.session())).andExpect(status().isOk());
    }

    @Test
    void photoReplacementAndConditionalRemovalSerializeInEitherOrder() throws Exception {
        var owner = roommateStudent("photo-overlap", "MALE", "ANY");
        try (var executor = Executors.newFixedThreadPool(2)) {
            for (String field : List.of("profile", "cover")) {
                String endpoint = "/api/profile/me/" + field + "-photo";
                for (boolean replacementFirst : List.of(true, false)) {
                    String oldUrl = uploadPhoto(owner, endpoint);
                    var firstLocked = new CountDownLatch(1);
                    var secondStarted = new CountDownLatch(1);
                    var commit = new CountDownLatch(1);
                    Future<String> first = executor.submit(() -> new TransactionTemplate(txManager).execute(tx -> {
                        try {
                            String newUrl = replacementFirst ? uploadPhoto(owner, endpoint) : null;
                            if (!replacementFirst) {
                                mvc.perform(delete(endpoint).session(owner.session()).with(csrf()).header("If-Match", tag(oldUrl)))
                                        .andExpect(status().isNoContent());
                            }
                            firstLocked.countDown();
                            assertTrue(commit.await(10, TimeUnit.SECONDS));
                            return newUrl;
                        } catch (Exception failure) {
                            throw new AssertionError(failure);
                        }
                    }));
                    assertTrue(firstLocked.await(10, TimeUnit.SECONDS));
                    Future<String> second = executor.submit(() -> {
                        secondStarted.countDown();
                        if (!replacementFirst) return uploadPhoto(owner, endpoint);
                        mvc.perform(delete(endpoint).session(owner.session()).with(csrf()).header("If-Match", tag(oldUrl)))
                                .andExpect(status().isPreconditionFailed());
                        return null;
                    });
                    try {
                        assertTrue(secondStarted.await(10, TimeUnit.SECONDS));
                        var blocked = assertThrows(DataAccessException.class, () -> jdbc.queryForObject(
                                "SELECT id FROM users WHERE id = ? FOR UPDATE NOWAIT", Long.class, owner.id()));
                        assertEquals(3572, assertInstanceOf(SQLException.class, blocked.getCause()).getErrorCode());
                        assertFalse(second.isDone());
                    } finally {
                        commit.countDown();
                    }
                    String firstUrl = first.get(10, TimeUnit.SECONDS);
                    String secondUrl = second.get(10, TimeUnit.SECONDS);
                    String finalUrl = replacementFirst ? firstUrl : secondUrl;
                    String path = field.equals("profile") ? "profilePhotoPath" : "coverPhotoPath";
                    mvc.perform(get("/api/my/profile").session(owner.session())).andExpect(jsonPath("$." + path).value(finalUrl));
                    mvc.perform(get(finalUrl).session(owner.session())).andExpect(status().isOk());
                    mvc.perform(get(oldUrl).session(owner.session())).andExpect(status().isNotFound());
                }
            }
        }
    }

    private String uploadPhoto(RoommateStudent account, String endpoint) throws Exception {
        var file = new MockMultipartFile("file", "photo.png", "image/png", UploadTestSupport.image("png"));
        var response = mvc.perform(multipart(endpoint).file(file).session(account.session()).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse();
        return JsonPath.read(response.getContentAsString(), "$.url");
    }

    private static String tag(String url) {
        return "\"" + url + "\"";
    }

    @Test
    void roommateEndpointsIgnoreLegacyOverridesAndKeepSocialConnectionsIndependent() throws Exception {
        var male = roommateStudent("male", "MALE", "FEMALE");
        var malePeer = roommateStudent("male-peer", "MALE", "FEMALE");
        var female = roommateStudent("female", "FEMALE", "ANY");
        var femalePeer = roommateStudent("female-peer", "FEMALE", "MALE");
        var other = roommateStudent("other", "OTHER", "ANY");
        var incomplete = roommateStudent("incomplete", "", "ANY");

        mvc.perform(get("/api/matches/feed").session(male.session()).param("genderPref", "FEMALE").param("size", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].userId").value(malePeer.id()));
        mvc.perform(get("/api/matches/feed").session(female.session()).param("genderPref", "ANY"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].userId").value(femalePeer.id()));
        for (var excluded : List.of(other, incomplete)) {
            mvc.perform(get("/api/matches/feed").session(excluded.session()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
            mvc.perform(get("/api/matches/explain/{id}", excluded.id()).session(male.session())).andExpect(status().isBadRequest());
        }
        mvc.perform(get("/api/matches/explain/{id}", female.id()).session(male.session())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/matches/explain/{id}", male.id()).session(female.session())).andExpect(status().isBadRequest());
        mvc.perform(get("/api/matches/explain/{id}", malePeer.id()).session(male.session())).andExpect(status().isOk());

        long requestId = sendConnection(male, malePeer, "SOCIAL");
        mvc.perform(put("/api/profile/me").session(malePeer.session()).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"campus\":\"FU02 Synthetic\",\"gender\":\"FEMALE\",\"genderPreference\":\"ANY\"}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/matches/explain/{id}", malePeer.id()).session(male.session())).andExpect(status().isBadRequest());
        mvc.perform(post("/api/requests/{id}/accept", requestId).session(female.session()).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/requests/{id}/accept", requestId).session(malePeer.session()).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.purpose").value("SOCIAL"));
        mvc.perform(get("/api/friends").session(male.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(malePeer.id().intValue())))
                .andExpect(jsonPath("$..email").isEmpty())
                .andExpect(jsonPath("$..contactEmail").isEmpty());
        mvc.perform(get("/api/chat/rooms").session(male.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].otherUserId", hasItem(malePeer.id().intValue())));
        assertEquals("ACCEPTED", matchRequests.findById(requestId).orElseThrow().getStatus());
    }

    @Test
    void matchingUsesCommittedGenderDuringAndAfterAConcurrentProfileUpdate() throws Exception {
        var male = roommateStudent("reader", "MALE", "ANY");
        var peer = roommateStudent("writer", "MALE", "ANY");
        CountDownLatch updated = new CountDownLatch(1);
        CountDownLatch allowCommit = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            var writer = executor.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(tx -> {
                try {
                    mvc.perform(put("/api/my/profile").session(peer.session()).with(csrf()).contentType(APPLICATION_JSON)
                                    .content("{\"gender\":\"FEMALE\"}"))
                            .andExpect(status().isOk()).andExpect(jsonPath("$.gender").value("FEMALE"));
                    updated.countDown();
                    assertTrue(allowCommit.await(15, TimeUnit.SECONDS));
                } catch (Exception ex) {
                    throw new AssertionError(ex);
                }
            }));
            try {
                assertTrue(updated.await(15, TimeUnit.SECONDS));
                mvc.perform(get("/api/matches/feed").session(male.session()))
                        .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
                mvc.perform(get("/api/matches/explain/{id}", peer.id()).session(male.session())).andExpect(status().isOk());
            } finally {
                allowCommit.countDown();
            }
            writer.get(15, TimeUnit.SECONDS);
        }
        mvc.perform(get("/api/matches/feed").session(male.session()).param("genderPref", "ANY"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/matches/explain/{id}", peer.id()).session(male.session())).andExpect(status().isBadRequest());
    }

    @Test
    void extendedContactsRequireIndividualConsentAndAnAcceptedUnblockedMatch() throws Exception {
        var owner = roommateStudent("contact-owner", "FEMALE", "ANY");
        var peer = roommateStudent("contact-peer", "MALE", "ANY");
        String ownerRoute = "/api/profiles/" + owner.id();
        saveContacts(owner, """
                {"contactVisible":true,"phone":"0700000100","whatsappNumber":"0094 (77) 123-4567",
                 "contactEmail":"campus+peer@GMAIL.COM","xUrl":"https://twitter.com/Campus_fixture/?s=1"}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.whatsappNumber").value("+94771234567"))
                .andExpect(jsonPath("$.contactEmail").value("campus+peer@gmail.com"))
                .andExpect(jsonPath("$.xUrl").value("https://x.com/Campus_fixture"))
                .andExpect(jsonPath("$.shareWhatsapp").value(false))
                .andExpect(jsonPath("$.shareContactEmail").value(false))
                .andExpect(jsonPath("$.shareX").value(false));
        mvc.perform(get(ownerRoute).session(owner.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.contactEmail").value("campus+peer@gmail.com"))
                .andExpect(jsonPath("$.email").doesNotExist());
        mvc.perform(get("/api/profile/me").session(owner.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.contactEmail").doesNotExist())
                .andExpect(jsonPath("$.whatsappNumber").doesNotExist())
                .andExpect(jsonPath("$.xUrl").doesNotExist());
        var request = sendConnection(peer, owner, "SOCIAL");
        saveContacts(owner, """
                {"shareWhatsapp":true,"shareContactEmail":true,"shareX":true}
                """).andExpect(status().isOk());
        mvc.perform(get(ownerRoute).session(peer.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.whatsappNumber").doesNotExist())
                .andExpect(jsonPath("$.contactEmail").doesNotExist())
                .andExpect(jsonPath("$.xUrl").doesNotExist());
        acceptConnection(owner, request, "SOCIAL");
        mvc.perform(get("/api/friends").session(peer.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(owner.id()))
                .andExpect(jsonPath("$..email").isEmpty())
                .andExpect(jsonPath("$..contactEmail").isEmpty());
        mvc.perform(get(ownerRoute).session(peer.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").value("0700000100"))
                .andExpect(jsonPath("$.whatsappNumber").value("+94771234567"))
                .andExpect(jsonPath("$.contactEmail").value("campus+peer@gmail.com"))
                .andExpect(jsonPath("$.xUrl").value("https://x.com/Campus_fixture"))
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.shareContactEmail").doesNotExist());
        saveContacts(owner, """
                {"contactEmail":"new@provider.example","whatsappNumber":"","xUrl":"","shareX":true}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.whatsappNumber").doesNotExist())
                .andExpect(jsonPath("$.xUrl").doesNotExist())
                .andExpect(jsonPath("$.shareWhatsapp").value(false))
                .andExpect(jsonPath("$.shareContactEmail").value(false))
                .andExpect(jsonPath("$.shareX").value(false));
        mvc.perform(get(ownerRoute).session(peer.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.contactEmail").doesNotExist());
        saveContacts(owner, """
                {"contactVisible":false,"shareContactEmail":true}
                """).andExpect(status().isOk());
        mvc.perform(get("/api/friends").session(peer.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(owner.id()))
                .andExpect(jsonPath("$..email").isEmpty())
                .andExpect(jsonPath("$..contactEmail").isEmpty());
        mvc.perform(get(ownerRoute).session(peer.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.contactEmail").doesNotExist());
        mvc.perform(post("/api/safety/block/{id}", peer.id()).session(owner.session()).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(get(ownerRoute).session(peer.session())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.contactEmail").doesNotExist());
    }

    @Test
    void socialLinksPreserveLegacyOwnerEditsAndRequireAuthorizedValidDestinations() throws Exception {
        var owner = roommateStudent("social-owner", "FEMALE", "ANY");
        var peer = roommateStudent("social-peer", "MALE", "ANY");
        String publicRoute = "/api/profiles/" + owner.id();
        String facebook = "HTTPS://WWW.FACEBOOK.COM/profile";
        String instagram = "https://instagram.com/profile/";
        mvc.perform(put("/api/profile/me").session(owner.session()).with(csrf()).contentType(APPLICATION_JSON)
                        .content("""
                                {"gender":"FEMALE","contactVisible":true,"facebookUrl":"  HTTPS://WWW.FACEBOOK.COM/profile  ",
                                 "instagramUrl":"https://instagram.com/profile/"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.facebookUrl").value(facebook))
                .andExpect(jsonPath("$.instagramUrl").value(instagram));

        var request = sendConnection(peer, owner, "SOCIAL");
        mvc.perform(get(publicRoute).session(peer.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.facebookUrl").doesNotExist())
                .andExpect(jsonPath("$.instagramUrl").doesNotExist());
        acceptConnection(owner, request, "SOCIAL");
        mvc.perform(get(publicRoute).session(peer.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.facebookUrl").value(facebook))
                .andExpect(jsonPath("$.instagramUrl").value(instagram));
        saveContacts(owner, "{\"contactVisible\":false}").andExpect(status().isOk());
        mvc.perform(get(publicRoute).session(peer.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.facebookUrl").doesNotExist())
                .andExpect(jsonPath("$.instagramUrl").doesNotExist());

        String legacy = "https://example.invalid/legacy-profile";
        jdbc.update("UPDATE profiles SET facebook_url = ?, instagram_url = ? WHERE user_id = ?", legacy, legacy, owner.id());
        mvc.perform(get("/api/my/profile").session(owner.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.facebookUrl").value(legacy))
                .andExpect(jsonPath("$.instagramUrl").value(legacy));
        saveContacts(owner, "{\"bio\":\"An unrelated edit\",\"contactVisible\":true}").andExpect(status().isOk())
                .andExpect(jsonPath("$.bio").value("An unrelated edit"))
                .andExpect(jsonPath("$.facebookUrl").value(legacy))
                .andExpect(jsonPath("$.instagramUrl").value(legacy));
        mvc.perform(get(publicRoute).session(peer.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.facebookUrl").doesNotExist())
                .andExpect(jsonPath("$.instagramUrl").doesNotExist());

        saveContacts(owner, """
                {"facebookUrl":"https://facebook.com/updated","instagramUrl":"https://WWW.INSTAGRAM.COM/updated"}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.facebookUrl").value("https://facebook.com/updated"))
                .andExpect(jsonPath("$.instagramUrl").value("https://WWW.INSTAGRAM.COM/updated"));
        saveContacts(owner, """
                {"facebookUrl":"", "instagramUrl":" "}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.facebookUrl").value(""))
                .andExpect(jsonPath("$.instagramUrl").value(""));
        mvc.perform(get(publicRoute).session(peer.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.facebookUrl").doesNotExist())
                .andExpect(jsonPath("$.instagramUrl").doesNotExist());
        mvc.perform(post("/api/safety/block/{id}", peer.id()).session(owner.session()).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(get(publicRoute).session(peer.session())).andExpect(status().isBadRequest());
    }

    @Test
    void extendedContactValidationRejectsInvalidValuesWithoutChangingPriorSettings() throws Exception {
        var owner = roommateStudent("contact-validation", "FEMALE", "ANY");
        saveContacts(owner, """
                {"whatsappNumber":"+44 7911 123456","contactEmail":"student@provider.example",
                 "xUrl":"https://x.com/student","shareContactEmail":true}
                """).andExpect(status().isOk());
        saveContacts(owner, """
                {"whatsappNumber":"0771234567","contactEmail":"student@example.com?subject=oops",
                 "xUrl":"https://x.com.example.test/student","shareContactEmail":false}
                """).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.whatsappNumber").exists())
                .andExpect(jsonPath("$.errors.contactEmail").exists())
                .andExpect(jsonPath("$.errors.xUrl").exists());
        for (String url : List.of("javascript:alert(1)", "https://user@x.com/student", "https://x.com/intent",
                "https://twitter.com/student/status/1", "https://x.com:443/student")) {
            saveContacts(owner, "{\"xUrl\":\"" + url + "\"}").andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.xUrl").exists());
        }
        mvc.perform(get("/api/my/profile").session(owner.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.whatsappNumber").value("+447911123456"))
                .andExpect(jsonPath("$.contactEmail").value("student@provider.example"))
                .andExpect(jsonPath("$.xUrl").value("https://x.com/student"))
                .andExpect(jsonPath("$.shareContactEmail").value(true));
    }

    private org.springframework.test.web.servlet.ResultActions saveContacts(RoommateStudent owner, String input) throws Exception {
        return mvc.perform(put("/api/my/profile").session(owner.session()).with(csrf())
                .contentType(APPLICATION_JSON).content(input));
    }

    @Test
    void requestsValidatePurposeAndKeepSocialAndRoommateAuthorizationDistinct() throws Exception {
        var male = roommateStudent("typed-male", "MALE", "ANY");
        var malePeer = roommateStudent("typed-male-peer", "male", "FEMALE");
        var female = roommateStudent("typed-female", "FEMALE", "MALE");
        var femalePeer = roommateStudent("typed-female-peer", "FEMALE", "ANY");
        var blank = roommateStudent("typed-blank", "", "ANY");
        var other = roommateStudent("typed-unsupported", "OTHER", "ANY");
        var missing = new RoommateStudent(null, signupAndLogin("typed-missing@example.invalid", "No profile"));
        mvc.perform(post("/api/requests/{id}", female.id()).session(male.session()).with(csrf()))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/requests/{id}?purpose=SOCIAL", female.id()).session(male.session()).with(csrf()))
                .andExpect(status().isBadRequest());
        for (String value : List.of("null", "0", "true", "\"FRIEND\"", "\"social\"", "\" ROOMMATE\"")) {
            mvc.perform(post("/api/requests/{id}", female.id()).session(male.session()).with(csrf())
                            .contentType(APPLICATION_JSON).content("{\"purpose\":" + value + "}"))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/requests/{id}", female.id()).session(male.session())
                        .contentType(APPLICATION_JSON).content("{\"purpose\":\"SOCIAL\"}"))
                .andExpect(status().isForbidden());
        for (var peer : List.of(female, blank, other)) {
            mvc.perform(connectionRequest(male, peer, "ROOMMATE")).andExpect(status().isBadRequest());
            mvc.perform(connectionRequest(peer, male, "ROOMMATE")).andExpect(status().isBadRequest());
        }
        mvc.perform(connectionRequest(missing, male, "ROOMMATE")).andExpect(status().isBadRequest());

        long maleRequest = sendConnection(male, malePeer, "ROOMMATE");
        assertEquals(maleRequest, sendConnection(malePeer, male, "ROOMMATE"));
        mvc.perform(connectionRequest(male, malePeer, "SOCIAL")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/requests/incoming").session(malePeer.session()))
                .andExpect(jsonPath("$[0].purpose").value("ROOMMATE"));
        mvc.perform(get("/api/requests/outgoing").session(male.session()))
                .andExpect(jsonPath("$[0].purpose").value("ROOMMATE"));
        acceptConnection(malePeer, maleRequest, "ROOMMATE");
        mvc.perform(connectionRequest(malePeer, male, "SOCIAL")).andExpect(status().isBadRequest());
        long femaleRequest = sendConnection(female, femalePeer, "ROOMMATE");
        acceptConnection(femalePeer, femaleRequest, "ROOMMATE");
        assertEquals(ConnectionPurpose.ROOMMATE, matchRequests.findById(femaleRequest).orElseThrow().getPurpose());

        long social = sendConnection(male, female, "SOCIAL");
        mvc.perform(get("/api/chat/rooms").session(male.session()))
                .andExpect(jsonPath("$[*].otherUserId", not(hasItem(female.id().intValue()))));
        mvc.perform(post("/api/requests/{id}/accept", social).session(other.session()).with(csrf()))
                .andExpect(status().isForbidden());
        acceptConnection(female, social, "SOCIAL");
        mvc.perform(get("/api/chat/rooms").session(male.session()))
                .andExpect(jsonPath("$[*].otherUserId", hasItem(female.id().intValue())));
        mvc.perform(get("/api/matches/explain/{id}", female.id()).session(male.session()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/matches/feed").session(male.session()))
                .andExpect(jsonPath("$.items[*].userId", not(hasItem(female.id().intValue()))));
        assertEquals(ConnectionPurpose.SOCIAL, matchRequests.findById(social).orElseThrow().getPurpose());

        jdbc.update("UPDATE users SET status = 'BANNED' WHERE id = ?", other.id());
        mvc.perform(connectionRequest(male, other, "SOCIAL")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/safety/block/{id}", femalePeer.id()).session(male.session()).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(connectionRequest(femalePeer, male, "SOCIAL")).andExpect(status().isBadRequest());
    }

    @Test
    void historicalPairsKeepTheirIntentAndCanReplaceClosedUntypedRequests() throws Exception {
        var sender = roommateStudent("old-sender", "MALE", "ANY");
        var recipient = roommateStudent("old-recipient", "FEMALE", "ANY");
        jdbc.update("INSERT INTO match_requests (from_user_id, to_user_id, status) VALUES (?, ?, 'PENDING')",
                sender.id(), recipient.id());
        long historical = jdbc.queryForObject(
                "SELECT id FROM match_requests WHERE from_user_id = ? AND to_user_id = ?",
                Long.class, sender.id(), recipient.id());
        mvc.perform(get("/api/requests/incoming").session(recipient.session()))
                .andExpect(jsonPath("$[0].id").value(historical)).andExpect(jsonPath("$[0].purpose").doesNotExist());
        mvc.perform(post("/api/requests/{id}/accept", historical).session(recipient.session()).with(csrf())
                        .contentType(APPLICATION_JSON).content("{\"purpose\":\"SOCIAL\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(connectionRequest(sender, recipient, "SOCIAL")).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/requests/{id}", historical).session(sender.session()).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        long replacement = sendConnection(sender, recipient, "SOCIAL");
        assertNotEquals(historical, replacement);
        assertNull(matchRequests.findById(historical).orElseThrow().getPurpose());
        acceptConnection(recipient, replacement, "SOCIAL");
    }

    @Test
    void roommateCreationAndAcceptanceReadCurrentGenderInsideAnEarlierMysqlSnapshot() throws Exception {
        var sender = roommateStudent("race-sender", "MALE", "ANY");
        var recipient = roommateStudent("race-recipient", "MALE", "ANY");
        var later = roommateStudent("race-later", "MALE", "ANY");
        long pending = sendConnection(sender, recipient, "ROOMMATE");
        var from = users.findById(sender.id()).orElseThrow();
        var to = users.findById(recipient.id()).orElseThrow();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            // Join the synthetic outer snapshot directly. The HTTP retry boundary owns its own transactions.
            afterConcurrentGenderCommit(executor, recipient, () -> assertEquals(
                    "Roommate requests require both students to declare the same eligible gender",
                    assertThrows(IllegalArgumentException.class, () -> matchRequestService.accept(to, pending)).getMessage()));
            afterConcurrentGenderCommit(executor, later, () -> assertThrows(IllegalArgumentException.class,
                    () -> matchRequestService.create(from, later.id(), ConnectionPurpose.ROOMMATE)));
        }
        var row = matchRequests.findById(pending).orElseThrow();
        assertEquals("PENDING", row.getStatus());
        assertEquals(ConnectionPurpose.ROOMMATE, row.getPurpose());
        mvc.perform(get("/api/chat/rooms").session(sender.session())).andExpect(jsonPath("$").isEmpty());
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM match_requests WHERE from_user_id = ? AND to_user_id = ?",
                Integer.class, sender.id(), later.id()));
    }

    @Test
    void roommateCreationAndAcceptanceHoldBothProfileLocksThroughCommit() throws Exception {
        var sender = roommateStudent("lock-sender", "MALE", "ANY");
        var recipient = roommateStudent("lock-recipient", "MALE", "ANY");
        var from = users.findById(sender.id()).orElseThrow();
        var to = users.findById(recipient.id()).orElseThrow();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            var id = new AtomicLong();
            withProfileLocksHeld(executor, sender, recipient, () -> {
                var created = matchRequestService.create(from, recipient.id(), ConnectionPurpose.ROOMMATE);
                assertEquals("PENDING", created.getStatus());
                assertEquals(ConnectionPurpose.ROOMMATE, created.getPurpose());
                id.set(created.getId());
            });
            withProfileLocksHeld(executor, sender, recipient, () -> {
                var accepted = matchRequestService.accept(to, id.get());
                assertEquals("ACCEPTED", accepted.getStatus());
                assertEquals(ConnectionPurpose.ROOMMATE, accepted.getPurpose());
            });
            assertEquals("ACCEPTED", matchRequests.findById(id.get()).orElseThrow().getStatus());
        }
    }

    private void withProfileLocksHeld(ExecutorService executor, RoommateStudent first, RoommateStudent second,
                                      TestAction action) throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var operation = executor.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            try {
                action.run();
                locked.countDown();
                assertTrue(release.await(15, TimeUnit.SECONDS));
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
        }));
        try {
            assertTrue(locked.await(15, TimeUnit.SECONDS));
            for (var student : List.of(first, second)) {
                var error = assertThrows(DataAccessException.class, () -> jdbc.queryForObject(
                        "SELECT gender FROM profiles WHERE user_id = ? FOR UPDATE NOWAIT", String.class, student.id()));
                var mysql = assertInstanceOf(SQLException.class, error.getCause());
                assertEquals(3572, mysql.getErrorCode());
            }
        } finally {
            release.countDown();
        }
        operation.get(15, TimeUnit.SECONDS);
    }

    private void afterConcurrentGenderCommit(ExecutorService executor, RoommateStudent target, TestAction action)
            throws Exception {
        var readSnapshot = new CountDownLatch(1);
        var committed = new CountDownLatch(1);
        var operation = executor.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            try {
                assertEquals("MALE", jdbc.queryForObject("SELECT gender FROM profiles WHERE user_id = ?", String.class, target.id()));
                readSnapshot.countDown();
                assertTrue(committed.await(15, TimeUnit.SECONDS));
                assertEquals("MALE", jdbc.queryForObject("SELECT gender FROM profiles WHERE user_id = ?", String.class, target.id()));
                action.run();
                tx.setRollbackOnly();
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
        }));
        try {
            assertTrue(readSnapshot.await(15, TimeUnit.SECONDS));
            mvc.perform(put("/api/my/profile").session(target.session()).with(csrf()).contentType(APPLICATION_JSON)
                            .content("{\"gender\":\"FEMALE\"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.gender").value("FEMALE"));
        } finally {
            committed.countDown();
        }
        operation.get(15, TimeUnit.SECONDS);
    }

    @FunctionalInterface
    private interface TestAction {
        void run() throws Exception;
    }

    private MockHttpServletRequestBuilder connectionRequest(
            RoommateStudent from, RoommateStudent to, String purpose) {
        return post("/api/requests/{id}", to.id()).session(from.session()).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"purpose\":\"" + purpose + "\"}");
    }

    private long sendConnection(RoommateStudent from, RoommateStudent to, String purpose) throws Exception {
        String response = mvc.perform(connectionRequest(from, to, purpose))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.purpose").value(purpose)).andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(response, "$.id")).longValue();
    }

    private void acceptConnection(RoommateStudent recipient, long id, String purpose) throws Exception {
        mvc.perform(post("/api/requests/{id}/accept", id).session(recipient.session()).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.purpose").value(purpose));
    }

    @Test
    void optionalPreferencesDistinguishExplicitClearsFromOmittedFields() throws Exception {
        String email = "synthetic-preference-clearing-" + System.nanoTime() + "@example.invalid";
        var session = signupAndLogin(email, "Synthetic Preferences");
        Long userId = users.findByEmail(email).orElseThrow().getId();
        String endpoint = "/api/my/prefs";
        List<String> fields = List.of(
                "sleepSchedule", "cleanliness", "noiseTolerance", "guests", "smokingOk", "drinkingOk", "introvert");
        Map<String, Object> saved = Map.of(
                "sleepSchedule", 3, "cleanliness", 4, "noiseTolerance", 2, "guests", 1,
                "smokingOk", false, "drinkingOk", true, "introvert", 5);
        String fullPayload = """
                {"sleepSchedule":3,"cleanliness":4,"noiseTolerance":2,"guests":1,
                 "smokingOk":false,"drinkingOk":true,"introvert":5}
                """;

        var empty = mvc.perform(get(endpoint).session(session)).andExpect(status().isOk());
        for (String field : fields) {
            empty.andExpect(jsonPath("$." + field).hasJsonPath())
                    .andExpect(jsonPath("$." + field).value(nullValue()));
        }
        mvc.perform(put(endpoint).session(session).with(csrf()).contentType(APPLICATION_JSON).content(fullPayload))
                .andExpect(status().isOk());
        var signedInAgain = mvc.perform(get(endpoint).session(login(email))).andExpect(status().isOk());
        for (String field : fields) {
            signedInAgain.andExpect(jsonPath("$." + field).value(saved.get(field)));
        }

        mvc.perform(put(endpoint).with(csrf()).contentType(APPLICATION_JSON).content("{\"sleepSchedule\":null}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(put(endpoint).session(session).contentType(APPLICATION_JSON).content("{\"sleepSchedule\":null}"))
                .andExpect(status().isForbidden());
        mvc.perform(put(endpoint).session(session).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"sleepSchedule\":null,\"cleanliness\":6}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(endpoint).session(session).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"sleepSchedule\":null,\"smokingOk\":\"invalid\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(endpoint).session(session)).andExpect(jsonPath("$.sleepSchedule").value(3));

        jdbc.update("UPDATE preferences SET updated_at='2020-01-01 00:00:00' WHERE user_id=?", userId);
        String storedTimestamp = jdbc.queryForObject(
                "SELECT CAST(updated_at AS CHAR) FROM preferences WHERE user_id=?", String.class, userId);
        for (String unchanged : List.of("{}", "{\"sleepSchedule\":3,\"smokingOk\":false}")) {
            mvc.perform(put(endpoint).session(session).with(csrf()).contentType(APPLICATION_JSON).content(unchanged))
                    .andExpect(status().isOk());
        }
        assertEquals(storedTimestamp, jdbc.queryForObject(
                "SELECT CAST(updated_at AS CHAR) FROM preferences WHERE user_id=?", String.class, userId));

        for (String field : fields) {
            var cleared = mvc.perform(put(endpoint).session(session).with(csrf()).contentType(APPLICATION_JSON)
                            .content("{\"%s\":null}".formatted(field)))
                    .andExpect(status().isOk());
            var reloaded = mvc.perform(get(endpoint).session(login(email))).andExpect(status().isOk());
            for (String otherField : fields) {
                if (field.equals(otherField)) {
                    cleared.andExpect(jsonPath("$." + field).hasJsonPath())
                            .andExpect(jsonPath("$." + field).value(nullValue()));
                    reloaded.andExpect(jsonPath("$." + field).hasJsonPath())
                            .andExpect(jsonPath("$." + field).value(nullValue()));
                } else {
                    cleared.andExpect(jsonPath("$." + otherField).value(saved.get(otherField)));
                    reloaded.andExpect(jsonPath("$." + otherField).value(saved.get(otherField)));
                }
            }
            mvc.perform(put(endpoint).session(session).with(csrf()).contentType(APPLICATION_JSON).content(fullPayload))
                    .andExpect(status().isOk());
        }
    }

    @Test
    void matchingApiUsesExplicitNullForUnavailableScoresAndRejectsInvalidPersistedAnswers() throws Exception {
        var viewer = roommateStudent("comparison-viewer", "MALE", "ANY");
        var candidate = roommateStudent("comparison-candidate", "MALE", "ANY");
        mvc.perform(put("/api/my/prefs").session(viewer.session()).with(csrf()).contentType(APPLICATION_JSON)
                        .content("""
                                {"sleepSchedule":3,"cleanliness":3,"noiseTolerance":3,"smokingOk":true,"drinkingOk":false}
                                """))
                .andExpect(status().isOk());
        mvc.perform(put("/api/my/prefs").session(candidate.session()).with(csrf()).contentType(APPLICATION_JSON)
                        .content("""
                                {"sleepSchedule":3,"cleanliness":3,"noiseTolerance":3,"smokingOk":true}
                                """))
                .andExpect(status().isOk());
        jdbc.update("UPDATE preferences SET noise_tolerance=6, smoking_ok=2 WHERE user_id=?", candidate.id());

        mvc.perform(get("/api/matches/feed").session(viewer.session()).param("keyword", "comparison-candidate"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].matchPercent").hasJsonPath())
                .andExpect(jsonPath("$.items[0].matchPercent").value(nullValue()))
                .andExpect(jsonPath("$.items[0].comparablePreferenceCount").value(2))
                .andExpect(jsonPath("$.items[0].totalPreferenceCount").value(7))
                .andExpect(jsonPath("$.items[0].whyMatched.length()").value(2));
        mvc.perform(get("/api/matches/explain/{id}", candidate.id()).session(viewer.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matchPercent").value(nullValue()))
                .andExpect(jsonPath("$.comparablePreferenceCount").value(2));

        mvc.perform(put("/api/my/prefs").session(candidate.session()).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"drinkingOk\":false}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/matches/explain/{id}", candidate.id()).session(viewer.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matchPercent").value(100))
                .andExpect(jsonPath("$.comparablePreferenceCount").value(3))
                .andExpect(jsonPath("$.whyMatched[2]").value("✅ Same drinking preference"));

        mvc.perform(put("/api/my/prefs").session(candidate.session()).with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"sleepSchedule\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sleepSchedule").value(nullValue()));
        mvc.perform(get("/api/matches/explain/{id}", candidate.id()).session(viewer.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matchPercent").value(nullValue()))
                .andExpect(jsonPath("$.comparablePreferenceCount").value(2));
    }

    private record RoommateStudent(Long id, MockHttpSession session) {}

    private RoommateStudent roommateStudent(String label, String gender, String preference) throws Exception {
        String email = "synthetic-" + label + "-" + System.nanoTime() + "@example.invalid";
        var session = signupAndLogin(email, label);
        mvc.perform(put("/api/my/profile").session(session).with(csrf()).contentType(APPLICATION_JSON)
                        .content("""
                                {"campus":"FU02 Synthetic","degree":"Computing","gender":"%s","genderPreference":"%s"}
                                """.formatted(gender, preference)))
                .andExpect(status().isOk());
        return new RoommateStudent(users.findByEmail(email).orElseThrow().getId(), session);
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

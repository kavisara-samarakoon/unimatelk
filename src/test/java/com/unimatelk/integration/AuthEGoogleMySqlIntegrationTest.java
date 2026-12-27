package com.unimatelk.integration;

import com.unimatelk.support.StaffMfaTestFixtures;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.unimatelk.config.AppProps;
import com.unimatelk.config.LoopbackGoogleTokenRevocation;
import com.unimatelk.identity.VerificationMailer;
import com.unimatelk.security.GoogleAccountPrincipal;
import com.unimatelk.security.StudentSessions;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.support.TestAccountSessions;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;
import tools.jackson.databind.json.JsonMapper;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.unimatelk.security.GoogleAccountPrincipal.ISSUER;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "server.servlet.session.cookie.secure=true",
        "app.identity.mode=enforcing", "app.identity.base-url=https://app.example.invalid",
        "app.approved-admin-account-ids=195002",
        "app.identity.reenrollment.active-key=1",
        "app.identity.reenrollment.keys=1:c3ludGhldGljLWFjYy1jLXRlc3Qta2V5LW9ubmx5LTMyLWJ5dGVz",
        "spring.jpa.show-sql=false"
})
@ContextConfiguration(initializers = B02MySqlIntegrationTest.DisposableDatabaseGuard.class)
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "UNIMATELK_AUTHE_GOOGLE_TEST", matches = "true")
@Import({AuthEGoogleMySqlIntegrationTest.Fixture.class, StaffMfaTestFixtures.VerifiedFactors.class,
        LoopbackGoogleTokenRevocation.class})
@DirtiesContext
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AuthEGoogleMySqlIntegrationTest {
    private static final AtomicReference<Instant> SESSION_TIME = new AtomicReference<>(Instant.now());
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String START = "/oauth2/authorization/google";
    private static final String CALLBACK = "/login/oauth2/code/google";
    private static final String RESULT = "/welcome/signin?google=";
    private static final String CLIENT_ID = "synthetic-oidc-client";
    private static final long STAFF_ID = 195002;
    private static final String STAFF_EMAIL = "synthetic-staff-authe@example.invalid";
    private static final String STAFF_PASSWORD = "Synthetic-auth-e-staff-fixture!";

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean
        FlywayMigrationStrategy disposableCutover() {
            return flyway -> {
                var jdbc = new JdbcTemplate(flyway.getConfiguration().getDataSource());
                String schema = jdbc.queryForObject("SELECT DATABASE()", String.class);
                if (schema == null || !schema.matches("unimatelk_authe_live_[a-z0-9]+_disposable")) {
                    throw new IllegalStateException("Expected a task-owned AUTH-E schema");
                }
                flyway.migrate();
                jdbc.update("UPDATE auth_identity_cutover SET enforcement_at=UTC_TIMESTAMP(3) WHERE id=1 AND enforcement_at IS NULL");
                jdbc.update("""
                        INSERT IGNORE INTO users (id,email,name,role,status,auth_provider,password_hash,
                            verified_email,email_verified_at,email_verification_method)
                        VALUES (?,?,'Synthetic Staff','ADMIN','ACTIVE','LOCAL',?,?,UTC_TIMESTAMP(3),'MAILBOX')
                        """, STAFF_ID, STAFF_EMAIL, new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder()
                        .encode(STAFF_PASSWORD), STAFF_EMAIL);
                jdbc.update("INSERT IGNORE INTO auth_staff_approval(account_id) VALUES (?)", STAFF_ID);
            };
        }

        @Bean @Primary
        StudentSessions timedStudentSessions() {
            return new StudentSessions(new Clock() {
                @Override public ZoneId getZone() { return ZoneOffset.UTC; }
                @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
                @Override public Instant instant() { return SESSION_TIME.get(); }
            });
        }

        @Bean(destroyMethod = "close")
        LocalOidc localOidc() throws Exception {
            return new LocalOidc();
        }

        @Bean
        URI googleRevocationEndpoint(LocalOidc provider) {
            return provider.revocationEndpoint();
        }

        @Bean
        InMemoryClientRegistrationRepository registrations(LocalOidc provider) {
            return new InMemoryClientRegistrationRepository(provider.registration("google"), provider.registration("other"));
        }
    }

    @LocalServerPort int port;
    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @Autowired LocalOidc provider;
    @Autowired AppProps appProps;
    @Autowired CurrentUserService currentUser;
    @Autowired OAuth2AuthorizedClientService authorizedClients;
    @MockitoBean(name = "verificationMailer") VerificationMailer verificationMailer;
    @MockitoBean(name = "accountDeletionClock") Clock deletionClock;
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        SESSION_TIME.set(Instant.now());
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
        provider.revokedTokens.clear();
        provider.revocationStatus = 200;
        provider.issueRefreshToken = false;
        when(deletionClock.instant()).thenAnswer(call -> Instant.now());
        when(deletionClock.millis()).thenAnswer(call -> System.currentTimeMillis());
    }

    @AfterAll
    static void cleanupMedia() throws Exception {
        B02MySqlIntegrationTest.cleanupUploadsDir();
    }

    // MockMvc csrf() decorates the shared filter repository. Exercise the real HTTP filter first.
    @Order(1)
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void studentCookieSurvivesAClientRestartButExpiresAtThirtyDays(boolean google) throws Exception {
        Instant issuedAt = SESSION_TIME.get();
        var email = "persist-" + UUID.randomUUID() + "@gmail.com";
        String previousCookie;
        String authenticatedCookie;
        try (var browser = HttpClient.newHttpClient()) {
            // An OAuth state request gives us a pre-login session for both flows.
            var start = exchange(browser, START, null, null, null);
            assertEquals(302, start.statusCode());
            previousCookie = sessionCookie(start);
            HttpResponse<String> signedIn;
            if (google) {
                var parameters = UriComponentsBuilder.fromUriString(start.headers().firstValue("Location").orElseThrow())
                        .build().getQueryParams();
                var code = provider.issue(UUID.randomUUID().toString(), email, null, true, parameters.getFirst("nonce"));
                signedIn = exchange(browser, CALLBACK + "?state=" + parameters.getFirst("state") + "&code=" + code,
                        previousCookie, null, null);
                assertEquals(302, signedIn.statusCode());
                assertTrue(signedIn.headers().firstValue("Location").orElseThrow().endsWith(RESULT + "success"));
                assertNotNull(provider.revokedTokens.poll(5, TimeUnit.SECONDS));
            } else {
                String password = "Synthetic-local-student-password!";
                jdbc.update("""
                        INSERT INTO users (email,name,role,status,auth_provider,password_hash,
                                           verified_email,email_verified_at,email_verification_method)
                        VALUES (?,'Login persistence fixture','STUDENT','ACTIVE','LOCAL',?,? ,UTC_TIMESTAMP(3),'MAILBOX')
                        """, email, new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(password), email);
                var csrf = exchange(browser, "/api/csrf", previousCookie, null, null);
                assertEquals(200, csrf.statusCode());
                String csrfCookie = cookieHeader(csrf, "XSRF-TOKEN").split(";", 2)[0];
                var token = JSON.readTree(csrf.body()).get("token").asString();
                signedIn = exchange(browser, "/api/auth/login", previousCookie + "; " + csrfCookie, token,
                        "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password));
                assertEquals(200, signedIn.statusCode());
            }
            String cookie = cookieHeader(signedIn, "JSESSIONID");
            assertTrue(cookie.contains("Max-Age=2592000"), "persistent lifetime");
            assertTrue(cookie.contains("; Secure"), "secure transport");
            assertTrue(cookie.contains("; HttpOnly"), "no JavaScript access");
            assertTrue(cookie.contains("SameSite=Lax"), "same-site policy");
            assertEquals(1, signedIn.headers().allValues("Set-Cookie").stream()
                    .filter(value -> value.startsWith("JSESSIONID=")).count());
            authenticatedCookie = sessionCookie(signedIn);
            assertNotEquals(previousCookie, authenticatedCookie);
        }

        // Carry only the persistent cookie into a fresh client, with no credentials or provider token.
        try (var reopened = HttpClient.newHttpClient()) {
            var resumed = exchange(reopened, "/api/me", authenticatedCookie, null, null);
            assertEquals(200, resumed.statusCode());
            assertEquals(email, JSON.readTree(resumed.body()).get("email").asString());
            var identity = exchange(reopened, "/api/users/me/public-id", authenticatedCookie, null, null);
            assertEquals(200, identity.statusCode());
            assertTrue(JSON.readTree(identity.body()).get("publicId").asString().matches("ULK(?:-[0-9A-F]{4}){5}"));
            assertTrue(resumed.headers().allValues("Set-Cookie").stream()
                    .noneMatch(value -> value.startsWith("JSESSIONID=")));
            assertEquals(401, exchange(reopened, "/api/me", previousCookie, null, null).statusCode());
            SESSION_TIME.set(issuedAt.plus(Duration.ofDays(30)).minusSeconds(1));
            assertEquals(200, exchange(reopened, "/api/me", authenticatedCookie, null, null).statusCode());
            SESSION_TIME.set(issuedAt.plus(Duration.ofDays(30)));
            assertEquals(401, exchange(reopened, "/api/me", authenticatedCookie, null, null).statusCode());
            assertEquals(401, exchange(reopened, "/api/me", authenticatedCookie, null, null).statusCode());
        }
    }

    private HttpResponse<String> exchange(HttpClient client, String path, String cookie, String csrf, String body)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (cookie != null) request.header("Cookie", cookie);
        if (csrf != null) request.header("X-XSRF-TOKEN", csrf);
        if (body != null) request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String cookieHeader(HttpResponse<?> response, String name) {
        return response.headers().allValues("Set-Cookie").stream()
                .filter(value -> value.startsWith(name + "=")).findFirst()
                .orElseThrow(() -> new AssertionError("Missing " + name + " on HTTP " + response.statusCode()
                        + " (cookie names: " + response.headers().allValues("Set-Cookie").stream()
                        .map(value -> value.split("=", 2)[0]).toList() + ")"));
    }

    private static String sessionCookie(HttpResponse<?> response) {
        return cookieHeader(response, "JSESSIONID").split(";", 2)[0];
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void authoritativeGoogleAccountUsesVerifiedMailboxAndStableBinding(boolean workspace) throws Exception {
        String subject = UUID.randomUUID().toString();
        String email = "auth-e-" + subject + (workspace ? "@campus.example.invalid" : "@gmail.com");
        String domain = workspace ? "campus.example.invalid" : null;
        var flow = begin("/profile?tab=photos&from=signin");
        String oldSessionId = flow.session().getId();
        assertEquals(RESULT + "success&next=%2Fprofile%3Ftab%3Dphotos%26from%3Dsignin",
                callback(flow, subject, email, domain, true, flow.nonce()).getResponse().getRedirectedUrl());
        var principal = principal(flow);
        long id = principal.accountId();
        assertNotEquals(oldSessionId, flow.session().getId());
        assertTrue(principal.hasCurrentFormat());
        assertEquals(0, principal.credentialVersion());
        assertEquals(1, count("""
                SELECT COUNT(*) FROM users WHERE id=? AND google_issuer=? AND google_subject=?
                AND verified_email=? AND email_verified_at IS NOT NULL AND email_verification_method='MAILBOX'
                AND identity_hold=FALSE AND role='STUDENT' AND status='ACTIVE' AND password_hash IS NULL
                """, id, ISSUER, subject, email));

        jdbc.update("UPDATE users SET name='Saved student', picture_url='/uploads/saved.png', credential_version=3 WHERE id=?", id);
        var returning = begin("//outside.example.invalid");
        assertEquals(RESULT + "success", callback(returning, subject, "changed@example.invalid", null, true,
                returning.nonce()).getResponse().getRedirectedUrl());
        assertEquals(id, principal(returning).accountId());
        assertEquals(3, principal(returning).credentialVersion());
        mvc.perform(get("/api/me").session(returning.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id)).andExpect(jsonPath("$.name").value("Saved student"))
                .andExpect(jsonPath("$.email").value(email)).andExpect(jsonPath("$.picture").value("/uploads/saved.png"))
                .andExpect(jsonPath("$.approvedAdmin").value(false)).andExpect(jsonPath("$.googleSubject").doesNotExist());
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE google_issuer=? AND google_subject=?", ISSUER, subject));
        mvc.perform(get("/api/me").session(flow.session())).andExpect(status().isUnauthorized());
    }

    @Test
    void thirdPartyUnverifiedAndInvalidNonceNeverEstablishAccount() throws Exception {
        String subject = UUID.randomUUID().toString();
        for (String scenario : new String[]{"third-party", "unverified", "invalid-nonce"}) {
            var flow = begin(null);
            boolean thirdParty = scenario.equals("third-party");
            assertEquals(RESULT + (thirdParty ? "mailbox" : "failed"), callback(flow, subject,
                    thirdParty ? "student@example.invalid" : "student@gmail.com", null, !scenario.equals("unverified"),
                    scenario.equals("invalid-nonce") ? "different-nonce" : flow.nonce()).getResponse().getRedirectedUrl());
            assertNull(flow.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY));
            mvc.perform(get("/api/me").session(flow.session())).andExpect(status().isUnauthorized());
        }
        assertEquals(0, count("SELECT COUNT(*) FROM users WHERE google_subject=?", subject));
    }

    @Test
    void olderExactBindingCanVerifyOnlyItsCanonicalAuthoritativeMailbox() throws Exception {
        String subject = UUID.randomUUID().toString();
        String email = "bound-" + subject + "@gmail.com";
        jdbc.update("""
                INSERT INTO users(email,name,role,status,auth_provider,google_issuer,google_subject,credential_version)
                VALUES (?,'Saved legacy name','STUDENT','ACTIVE','GOOGLE',?,?,5)
                """, email, ISSUER, subject);
        long id = jdbc.queryForObject("SELECT id FROM users WHERE email=?", Long.class, email);
        var changed = begin(null);
        assertEquals(RESULT + "failed", callback(changed, subject, "another@gmail.com", null, true, changed.nonce())
                .getResponse().getRedirectedUrl());
        assertNull(changed.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY));
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND verified_email IS NULL", id));

        var exact = begin(null);
        assertEquals(RESULT + "success", callback(exact, subject, email, null, true, exact.nonce())
                .getResponse().getRedirectedUrl());
        assertEquals(id, principal(exact).accountId());
        assertEquals(5, principal(exact).credentialVersion());
        assertEquals(1, count("""
                SELECT COUNT(*) FROM users WHERE id=? AND email=? AND verified_email=? AND name='Saved legacy name'
                AND email_verification_method='MAILBOX' AND email_verified_at IS NOT NULL
                """, id, email, email));
        mvc.perform(get("/api/me").session(exact.session())).andExpect(status().isOk());
    }

    @Test
    void collisionCancellationAndAuthenticatedSessionLeaveAccountsUntouched() throws Exception {
        String email = "local-" + UUID.randomUUID() + "@gmail.com";
        jdbc.update("""
                INSERT INTO users(email,name,role,status,auth_provider,password_hash,verified_email,email_verified_at,email_verification_method)
                VALUES (?,'Existing student','STUDENT','ACTIVE','LOCAL','fixture-local-hash',?,UTC_TIMESTAMP(3),'MAILBOX')
                """, email, email);
        long id = jdbc.queryForObject("SELECT id FROM users WHERE email=?", Long.class, email);
        String subject = UUID.randomUUID().toString();
        var collision = begin(null);
        assertEquals(RESULT + "existing", callback(collision, subject, email, null, true, collision.nonce())
                .getResponse().getRedirectedUrl());
        assertNull(collision.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY));

        var cancelled = begin(null);
        mvc.perform(get(CALLBACK).session(cancelled.session()).param("state", cancelled.state())
                .param("error", "access_denied")).andExpect(redirectedUrl(RESULT + "cancelled"));
        assertNull(cancelled.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY));

        var conflict = begin(null);
        var original = new SecurityContextImpl(TestAccountSessions.local(id, email));
        conflict.session().setAttribute(SPRING_SECURITY_CONTEXT_KEY, original);
        mvc.perform(get(START).session(conflict.session())).andExpect(redirectedUrl(RESULT + "conflict"));
        assertEquals(RESULT + "conflict", callback(conflict, subject, email, null, true, conflict.nonce())
                .getResponse().getRedirectedUrl());
        assertSame(original, conflict.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY));
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND auth_provider='LOCAL' AND google_subject IS NULL", id));
        assertEquals(0, count("SELECT COUNT(*) FROM users WHERE google_subject=?", subject));
        mvc.perform(get("/oauth2/authorization/other")).andExpect(status().isForbidden());
        mvc.perform(get("/login/oauth2/code/other")).andExpect(status().isForbidden());
    }

    @Test
    void concurrentRegistrationPreservesOneBindingAndLiveAccessIsRevoked() throws Exception {
        String subject = UUID.randomUUID().toString();
        String email = "race-" + subject + "@gmail.com";
        var first = begin(null);
        var second = begin(null);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = workers.submit(() -> callback(first, subject, email, null, true, first.nonce()));
            var b = workers.submit(() -> callback(second, subject, email, null, true, second.nonce()));
            assertTrue(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS)).stream()
                    .anyMatch(result -> (RESULT + "success").equals(result.getResponse().getRedirectedUrl())));
        }
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE google_issuer=? AND google_subject=?", ISSUER, subject));
        var session = begin(null);
        assertEquals(RESULT + "success", callback(session, subject, email, null, true, session.nonce())
                .getResponse().getRedirectedUrl());
        long id = principal(session).accountId();
        var authentication = ((SecurityContext) session.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY)).getAuthentication();
        assertEquals(id, currentUser.requireExistingActiveSessionUser(authentication).getId());
        mvc.perform(get("/ws/info").session(session.session())).andExpect(status().isOk());
        mvc.perform(put("/api/my/prefs").session(session.session()).with(csrf()).contentType("application/json")
                .content("{\"sleepSchedule\":3}")).andExpect(status().isOk());
        mvc.perform(get("/api/admin/users").session(session.session())).andExpect(status().isForbidden());
        String photo = "profiles/" + id + "/profile-123.png";
        var file = Path.of(appProps.getUploadsDir()).resolve(photo);
        Files.createDirectories(file.getParent());
        assertTrue(ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", file.toFile()));
        jdbc.update("UPDATE users SET picture_url=? WHERE id=?", "/uploads/" + photo, id);
        mvc.perform(get("/uploads/" + photo).session(session.session())).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"));

        jdbc.update("UPDATE users SET status='BANNED' WHERE id=?", id);
        mvc.perform(get("/api/me").session(session.session())).andExpect(status().isForbidden());
        var blocked = begin(null);
        assertEquals(RESULT + "failed", callback(blocked, subject, email, null, true, blocked.nonce())
                .getResponse().getRedirectedUrl());
        assertNull(blocked.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY));
        jdbc.update("UPDATE users SET status='ACTIVE', credential_version=credential_version+1 WHERE id=?", id);
        mvc.perform(get("/ws/info").session(session.session())).andExpect(status().isUnauthorized());
        mvc.perform(get("/uploads/" + photo).session(session.session()))
                .andExpect(status().isUnauthorized());
        mvc.perform(put("/api/my/prefs").session(session.session()).with(csrf()).contentType("application/json")
                .content("{\"sleepSchedule\":2}")).andExpect(status().isUnauthorized());
        assertThrows(AccessDeniedException.class, () -> currentUser.requireExistingActiveSessionUser(authentication));
        assertEquals(1, count("SELECT COUNT(*) FROM preferences WHERE user_id=? AND sleep_schedule=3", id));
    }

    @Test
    void googleStudentCanRevokeAllSessionsAndReturnThroughTheSameBinding() throws Exception {
        String subject = UUID.randomUUID().toString();
        String email = "security-" + subject + "@gmail.com";
        var first = begin(null);
        var second = begin(null);
        for (var session : List.of(first, second)) {
            assertEquals(RESULT + "success", callback(session, subject, email, null, true, session.nonce())
                    .getResponse().getRedirectedUrl());
        }
        long id = principal(first).accountId();
        long version = principal(first).credentialVersion();
        assertEquals(id, principal(second).accountId());
        mvc.perform(get("/api/me").session(first.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.accountSecurity").value("GOOGLE"));
        mvc.perform(get("/api/my/roommate-availability").session(first.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("SEEKING"));
        mvc.perform(put("/api/my/roommate-availability").session(first.session()).with(csrf()).contentType("application/json")
                .content("{\"state\":\"PAUSED\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("PAUSED"));
        mvc.perform(get("/api/my/roommate-availability").session(second.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("PAUSED"));
        mvc.perform(get("/api/auth/email-change").session(first.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.currentEmail").value(email))
                .andExpect(jsonPath("$.verified").value(true))
                .andExpect(jsonPath("$.changeAvailable").value(false));
        mvc.perform(post("/api/auth/email-change/request").session(first.session()).with(csrf()).contentType("application/json")
                .content("""
                        {"newEmail":"other@example.invalid", "currentPassword":"Synthetic-1"}
                        """)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/email-change/confirm").session(first.session()).with(csrf()).contentType("application/json")
                .content("""
                        {"token":"ec1.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "currentPassword":"Synthetic-1"}
                        """)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/change-password").session(first.session()).with(csrf()).contentType("application/json")
                .content("""
                        {"currentPassword":"Synthetic-1", "newPassword":"Synthetic-2", "confirmPassword":"Synthetic-2"}
                        """)).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout-all").session(first.session())).andExpect(status().isForbidden());
        assertEquals(version, count("SELECT credential_version FROM users WHERE id=?", id));
        mvc.perform(post("/api/auth/logout-all").session(first.session()).with(csrf())).andExpect(status().isNoContent());
        assertTrue(first.session().isInvalid());
        mvc.perform(get("/api/my/prefs").session(second.session())).andExpect(status().isUnauthorized());
        assertTrue(second.session().isInvalid());
        assertEquals(1, count("""
                SELECT COUNT(*) FROM users WHERE id=? AND google_issuer=? AND google_subject=? AND auth_provider='GOOGLE'
                  AND status='ACTIVE' AND password_hash IS NULL AND credential_version=?
                """, id, ISSUER, subject, version + 1));
        var fresh = begin(null);
        assertEquals(RESULT + "success", callback(fresh, subject, email, null, true, fresh.nonce())
                .getResponse().getRedirectedUrl());
        assertEquals(id, principal(fresh).accountId());
        assertEquals(version + 1, principal(fresh).credentialVersion());
    }

    @Test
    void googleEnrollmentCanWinAnEmailChangeDestinationWithoutLinkingAccounts() throws Exception {
        String subject = UUID.randomUUID().toString();
        String target = "email-change-" + subject + "@gmail.com";
        String old = "email-change-" + subject + "@example.invalid";
        String password = "Synthetic-email-change-password";
        String hash = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(password);
        jdbc.update("""
                INSERT INTO users(email,name,role,status,auth_provider,password_hash,verified_email,email_verified_at,email_verification_method)
                VALUES (?,'Synthetic local','STUDENT','ACTIVE','LOCAL',?,?,UTC_TIMESTAMP(3),'MAILBOX')
                """, old, hash, old);
        long localId = count("SELECT id FROM users WHERE sign_in_email=?", old);
        var login = mvc.perform(post("/api/auth/login").with(csrf()).contentType("application/json")
                .content("""
                        {"email":"%s","password":"%s"}
                        """.formatted(old, password))).andExpect(status().isOk()).andReturn();
        var localSession = (MockHttpSession) login.getRequest().getSession(false);
        var links = new LinkedBlockingQueue<URI>();
        doAnswer(call -> {
            links.add(call.getArgument(1));
            return null;
        }).when(verificationMailer).sendEmailChangeLink(eq(target), any());
        mvc.perform(post("/api/auth/email-change/request").session(localSession).with(csrf()).contentType("application/json")
                .content("""
                        {"newEmail":"%s","currentPassword":"%s"}
                        """.formatted(target, password))).andExpect(status().isAccepted());
        var link = links.poll(5, TimeUnit.SECONDS);
        assertNotNull(link);
        var flow = begin(null);
        assertEquals(RESULT + "success", callback(flow, subject, target, null, true, flow.nonce())
                .getResponse().getRedirectedUrl());
        assertNotEquals(localId, principal(flow).accountId());
        mvc.perform(post("/api/auth/email-change/confirm").session(localSession).with(csrf()).contentType("application/json")
                .content("""
                        {"token":"%s","currentPassword":"%s"}
                        """.formatted(link.getFragment().substring("token=".length()), password)))
                .andExpect(status().isConflict());
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND sign_in_email=? AND password_hash=?", localId, old, hash));
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE google_subject=? AND sign_in_email=? AND password_hash IS NULL", subject, target));
    }

    @Test
    void unsuccessfulRevocationStopsSignInBeforeCreatingAnAccount() throws Exception {
        String subject = UUID.randomUUID().toString();
        String email = "revoke-" + subject + "@gmail.com";
        provider.revocationStatus = 503;
        var attempt = begin(null);
        var rejected = callback(attempt, subject, email, null, true, attempt.nonce());
        assertEquals(RESULT + "failed", rejected.getResponse().getRedirectedUrl());
        assertNull(attempt.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY));
        assertEquals(0, count("SELECT COUNT(*) FROM users WHERE google_subject=?", subject));
        assertEquals(List.of("token=fixture-access%2B%26"), List.copyOf(provider.revokedTokens));
        assertNull(authorizedClients.loadAuthorizedClient("google", subject));

        provider.revocationStatus = 200;
        provider.issueRefreshToken = true;
        var retry = googleStudent(subject, email);
        assertEquals(subject, principal(retry).getSubject());
        assertEquals(List.of("token=fixture-access%2B%26", "token=fixture-refresh"),
                List.copyOf(provider.revokedTokens));
        assertNull(authorizedClients.loadAuthorizedClient("google", subject));
    }

    @Test
    void googleDeletionBindsMailboxProofToInitiatingSessionAndInvalidatesOrdinarySignIn() throws Exception {
        String subject = UUID.randomUUID().toString();
        String email = "close-" + subject + "@gmail.com";
        var first = googleStudent(subject, email);
        var peer = googleStudent(subject, email);
        var outsider = googleStudent(UUID.randomUUID().toString(), "outside-" + subject + "@gmail.com");
        long id = principal(first).accountId();
        assertEquals(3, provider.revokedTokens.size());
        assertNull(authorizedClients.loadAuthorizedClient("google", subject));
        var priorSignIn = begin(null);
        mvc.perform(post(DELETE_GOOGLE + "/request").session(first.session()).contentType("application/json")
                .content("{\"acknowledgement\":\"DELETE\"}")).andExpect(status().isForbidden());
        String token = deletionLink(first, email);
        mvc.perform(post(DELETE_GOOGLE + "/request").session(first.session()).with(csrf()).contentType("application/json")
                .content("{\"acknowledgement\":\"DELETE\"}")).andExpect(status().isTooManyRequests());
        mvc.perform(get(DELETE_GOOGLE + "/confirm").session(first.session())).andExpect(status().isMethodNotAllowed());
        mvc.perform(post(DELETE_GOOGLE + "/confirm").session(first.session()).contentType("application/json")
                .content(confirmation(token))).andExpect(status().isForbidden());
        confirmDeletion(peer, token, 400);
        confirmDeletion(outsider, token, 400);
        confirmDeletion(first, token.substring(4), 400);
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND status='ACTIVE'", id));
        confirmDeletion(first, token, 204);
        assertEquals(3, provider.revokedTokens.size());
        assertNull(authorizedClients.loadAuthorizedClient("google", subject));
        assertTrue(first.session().isInvalid());
        mvc.perform(get("/api/me").session(peer.session())).andExpect(status().isUnauthorized());
        assertEquals(1, count("""
                SELECT COUNT(*) FROM users WHERE id=? AND status='DELETED' AND email IS NULL
                  AND google_issuer IS NULL AND google_subject IS NULL AND verified_email IS NULL
                """, id));
        assertEquals(RESULT + "failed", callback(priorSignIn, subject, email, null, true, priorSignIn.nonce())
                .getResponse().getRedirectedUrl());
        var registered = googleStudent(subject, email);
        assertNotEquals(id, principal(registered).accountId());
        confirmDeletion(registered, token, 400);
    }

    @Test
    void googleDeletionProofExpiresAndCannotSurviveRevocationOrRestriction() throws Exception {
        String subject = UUID.randomUUID().toString();
        String email = "expire-" + subject + "@gmail.com";
        var first = googleStudent(subject, email);
        long id = principal(first).accountId();
        Instant now = Instant.now();
        when(deletionClock.instant()).thenReturn(now);
        String expired = deletionLink(first, email);
        when(deletionClock.instant()).thenReturn(now.plusSeconds(601));
        confirmDeletion(first, expired, 400);
        String current = deletionLink(first, email);
        confirmDeletion(first, expired, 400);
        var other = googleStudent(subject, email);
        mvc.perform(post("/api/auth/logout-all").session(other.session()).with(csrf())).andExpect(status().isNoContent());
        confirmDeletion(first, current, 401);
        var fresh = googleStudent(subject, email);
        confirmDeletion(fresh, current, 400);
        String restricted = deletionLink(fresh, email);
        jdbc.update("UPDATE users SET status='TEMP_BLOCKED' WHERE id=?", id);
        confirmDeletion(fresh, restricted, 403);
        jdbc.update("UPDATE users SET status='ACTIVE', credential_version=credential_version+2 WHERE id=?", id);
        confirmDeletion(fresh, restricted, 401);
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND status='ACTIVE'", id));
    }

    @Test
    void googleHoldAppliesToExactSubjectEvenWhenItsVerifiedEmailChanges() throws Exception {
        String subject = UUID.randomUUID().toString();
        String email = "held-" + subject + "@gmail.com";
        String alternate = "other-held-" + subject + "@gmail.com";
        var account = googleStudent(subject, email);
        long id = principal(account).accountId();
        jdbc.update("INSERT INTO moderation_cases (reported_user_id,status) VALUES (?,'OPEN')", id);
        long caseId = count("SELECT id FROM moderation_cases WHERE reported_user_id=?", id);
        var login = mvc.perform(post("/api/auth/login").with(csrf()).contentType("application/json")
                .content("""
                        {"email":"%s","password":"%s"}
                        """.formatted(STAFF_EMAIL, STAFF_PASSWORD))).andExpect(status().isOk()).andReturn();
        var staff = (MockHttpSession) login.getRequest().getSession(false);
        String hold = "/api/admin/cases/" + caseId + "/reenrollment-hold";
        mvc.perform(post(hold).session(staff).with(csrf()).contentType("application/json")
                .content("{\"reason\":\"Synthetic Google case decision\"}")).andExpect(status().isNoContent());
        assertEquals(2, count("SELECT COUNT(*) FROM auth_reenrollment_hold WHERE case_id=? AND created_by=?", caseId, STAFF_ID));
        confirmDeletion(account, deletionLink(account, email), 204);
        var blocked = begin(null);
        assertEquals(RESULT + "failed", callback(blocked, subject, alternate, null, true, blocked.nonce())
                .getResponse().getRedirectedUrl());
        assertEquals(0, count("SELECT COUNT(*) FROM users WHERE google_subject=? OR sign_in_email=?", subject, alternate));
        mvc.perform(post(hold + "/release").session(staff).with(csrf()).contentType("application/json")
                .content("{\"reason\":\"Synthetic staff release\"}")).andExpect(status().isNoContent());
        assertEquals(2, count("""
                SELECT COUNT(*) FROM auth_reenrollment_hold WHERE case_id=? AND released_by=? AND identifier_digest IS NULL
                """, caseId, STAFF_ID));
        assertNotEquals(id, principal(googleStudent(subject, alternate)).accountId());
    }

    private static final String DELETE_GOOGLE = "/api/auth/account-deletion/google";

    private Flow googleStudent(String subject, String email) throws Exception {
        var flow = begin(null);
        assertEquals(RESULT + "success", callback(flow, subject, email, null, true, flow.nonce())
                .getResponse().getRedirectedUrl());
        return flow;
    }

    private String deletionLink(Flow flow, String email) throws Exception {
        var links = new LinkedBlockingQueue<URI>();
        doAnswer(call -> {
            links.add(call.getArgument(1));
            return null;
        }).when(verificationMailer).sendDeletionLink(eq(email), any());
        mvc.perform(post(DELETE_GOOGLE + "/request").session(flow.session()).with(csrf()).contentType("application/json")
                .content("{\"acknowledgement\":\"DELETE\"}")).andExpect(status().isAccepted());
        var link = links.poll(5, TimeUnit.SECONDS);
        assertNotNull(link);
        assertEquals("https", link.getScheme());
        assertEquals("/welcome/confirm-account-deletion", link.getPath());
        assertTrue(link.getFragment().startsWith("token=dc1."));
        return link.getFragment().substring("token=".length());
    }

    private void confirmDeletion(Flow flow, String token, int outcome) throws Exception {
        mvc.perform(post(DELETE_GOOGLE + "/confirm").session(flow.session()).with(csrf()).contentType("application/json")
                .content(confirmation(token))).andExpect(status().is(outcome));
    }

    private static String confirmation(String token) {
        return "{\"token\":\"" + token + "\",\"acknowledgement\":\"DELETE\"}";
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    private Flow begin(String next) throws Exception {
        mvc.perform(get("/api/auth/google-availability")).andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true));
        var start = get(START);
        if (next != null) start.param("next", next);
        var result = mvc.perform(start).andExpect(status().isFound()).andReturn();
        var params = UriComponentsBuilder.fromUriString(result.getResponse().getRedirectedUrl()).build().getQueryParams();
        return new Flow((MockHttpSession) result.getRequest().getSession(false),
                UriUtils.decode(params.getFirst("state"), UTF_8), UriUtils.decode(params.getFirst("nonce"), UTF_8));
    }

    private MvcResult callback(Flow flow, String subject, String email, String domain, boolean verified, String nonce) throws Exception {
        String code = provider.issue(subject, email, domain, verified, nonce);
        return mvc.perform(get(CALLBACK).session(flow.session()).param("state", flow.state()).param("code", code)
                        .with(request -> {
                            request.setRequestedSessionId(flow.session().getId());
                            request.setRequestedSessionIdValid(true);
                            return request;
                        }))
                .andExpect(status().isFound()).andExpect(header().string("Referrer-Policy", "no-referrer")).andReturn();
    }

    private static GoogleAccountPrincipal principal(Flow flow) {
        var security = (SecurityContext) flow.session().getAttribute(SPRING_SECURITY_CONTEXT_KEY);
        return assertInstanceOf(GoogleAccountPrincipal.class, security.getAuthentication().getPrincipal());
    }

    private record Flow(MockHttpSession session, String state, String nonce) {}

    /** Loopback token and JWKS endpoints. Spring performs its ordinary code exchange and JWT validation. */
    private static final class LocalOidc implements AutoCloseable {
        private final HttpServer server;
        private final RSAKey key = new RSAKeyGenerator(2048).keyID("fixture").generate();
        private final ConcurrentHashMap<String, String> codes = new ConcurrentHashMap<>();
        private final LinkedBlockingQueue<String> revokedTokens = new LinkedBlockingQueue<>();
        private volatile int revocationStatus = 200;
        private volatile boolean issueRefreshToken;

        LocalOidc() throws Exception {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/jwks", exchange -> json(exchange, 200, new JWKSet(key.toPublicJWK()).toString()));
            server.createContext("/revoke", exchange -> {
                String form = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                if (!"POST".equals(exchange.getRequestMethod()) || exchange.getRequestURI().getRawQuery() != null
                        || !"application/x-www-form-urlencoded".equals(exchange.getRequestHeaders().getFirst("Content-Type"))) {
                    json(exchange, 400, "{\"error\":\"invalid_request\"}");
                    return;
                }
                revokedTokens.add(form);
                json(exchange, revocationStatus, "{}");
            });
            server.createContext("/token", exchange -> {
                String form = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                String code = Arrays.stream(form.split("&")).filter(field -> field.startsWith("code="))
                        .findFirst().map(field -> field.substring(5)).orElse("");
                String jwt = codes.remove(code);
                if (jwt == null) {
                    json(exchange, 400, "{\"error\":\"invalid_grant\"}");
                    return;
                }
                String refresh = issueRefreshToken ? ",\"refresh_token\":\"fixture-refresh\"" : "";
                json(exchange, 200, """
                        {"access_token":"fixture-access+&","token_type":"Bearer","expires_in":300,"id_token":"%s"%s}
                        """.formatted(jwt, refresh));
            });
            server.start();
        }

        URI revocationEndpoint() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/revoke");
        }

        ClientRegistration registration(String id) {
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            return ClientRegistration.withRegistrationId(id).clientId(CLIENT_ID).clientSecret("fixture-client-secret")
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                    .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}").scope("openid", "email")
                    .issuerUri(ISSUER).authorizationUri(origin + "/authorize").tokenUri(origin + "/token")
                    .jwkSetUri(origin + "/jwks").build();
        }

        String issue(String subject, String email, String domain, boolean verified, String nonce) throws Exception {
            var now = Instant.now();
            var claims = new JWTClaimsSet.Builder().issuer(ISSUER).subject(subject).audience(CLIENT_ID)
                    .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300)))
                    .claim("nonce", nonce).claim("email", email).claim("email_verified", verified)
                    .claim("name", "Synthetic Google student").claim("role", "ADMIN");
            if (domain != null) claims.claim("hd", domain);
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT)
                    .keyID(key.getKeyID()).build(), claims.build());
            jwt.sign(new RSASSASigner(key));
            String code = UUID.randomUUID().toString();
            codes.put(code, jwt.serialize());
            return code;
        }

        private static void json(HttpExchange exchange, int status, String body) throws IOException {
            try (exchange) {
                var bytes = body.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        }

        @Override
        public void close() { server.stop(0); }
    }
}

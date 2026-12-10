package com.unimatelk.integration;

import com.unimatelk.config.AppProps;
import com.unimatelk.identity.VerificationMailer;
import com.unimatelk.recovery.RecoveryMailer;
import com.unimatelk.support.UploadTestSupport;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.socket.sockjs.support.AbstractSockJsService;
import org.springframework.web.socket.sockjs.support.SockJsHttpRequestHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verifyNoInteractions;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "app.identity.mode=enforcing",
        "app.identity.base-url=https://synthetic.example.invalid", "app.identity.login-source=100",
        "app.identity.confirm-source=100", "app.identity.mail-source=100", "app.identity.mail-queue=4",
        "app.identity.transport-write-ms=750", "app.identity.transport-stream-bytes=1048576",
        "app.approved-admin-account-ids=195001",
        "server.shutdown=immediate",
        "app.recovery.enabled=true", "app.recovery.base-url=https://synthetic.example.invalid",
        "spring.jpa.show-sql=false", "logging.level.org.flywaydb=INFO"
})
@ContextConfiguration(initializers = B02MySqlIntegrationTest.DisposableDatabaseGuard.class)
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "UNIMATELK_AUTHB_ENFORCING_TEST", matches = "true")
@Import(AuthBMySqlIntegrationTest.CutoverFixture.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class AuthBMySqlIntegrationTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PASSWORD = "Synthetic-authb-password-1";
    private static final String REPLACEMENT = "Synthetic-authb-replacement-2";
    private static final String STAFF = "synthetic-staff-authb@example.invalid";
    private static final long STAFF_ID = 195001;
    private static final LinkedBlockingQueue<Mail> MAIL = new LinkedBlockingQueue<>();
    private record Mail(String email, URI link) {}

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired SimpUserRegistry subscriptions;
    @Autowired SimpMessagingTemplate broker;
    @Autowired TransportProbe transportProbe;
    @Autowired org.springframework.context.ApplicationContext applicationContext;
    @Autowired org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler simpleBroker;
    @Autowired AppProps appProps;
    @Autowired @Qualifier("stompWebSocketHandlerMapping") SimpleUrlHandlerMapping stompMapping;
    @MockitoBean(name = "recoveryMailer") RecoveryMailer recoveryMailer;
    @MockitoBean(name = "verificationMailer") VerificationMailer verificationMailer;

    @TestConfiguration(proxyBeanMethods = false)
    static class CutoverFixture {
        @Bean
        TransportProbe transportProbe() { return new TransportProbe(); }

        @Bean
        WebServerFactoryCustomizer<TomcatServletWebServerFactory> smallTestSendBuffer() {
            return server -> server.addConnectorCustomizers(connector ->
                    assertTrue(connector.setProperty("socket.txBufSize", "1024")));
        }

        @Bean
        FilterRegistrationBean<jakarta.servlet.Filter> observeRealWrites(TransportProbe probe) {
            var filter = new FilterRegistrationBean<jakarta.servlet.Filter>();
            filter.addUrlPatterns("/ws/*");
            filter.setAsyncSupported(true);
            filter.setFilter((request, response, chain) -> {
                var path = ((HttpServletRequest) request).getRequestURI();
                if (!path.endsWith("/xhr_streaming")) {
                    chain.doFilter(request, response);
                    return;
                }
                chain.doFilter(request, new HttpServletResponseWrapper((HttpServletResponse) response) {
                    @Override public ServletOutputStream getOutputStream() throws IOException {
                        var output = super.getOutputStream();
                        return new ServletOutputStream() {
                            @Override public boolean isReady() { return output.isReady(); }
                            @Override public void setWriteListener(WriteListener listener) { output.setWriteListener(listener); }
                            @Override public void write(int value) throws IOException { output.write(value); }
                            @Override public void write(byte[] bytes, int start, int size) throws IOException {
                                probe.observe(path, bytes, start, size, () -> output.write(bytes, start, size));
                            }
                        };
                    }

                    @Override public void flushBuffer() throws IOException { probe.flush(path, super::flushBuffer); }
                });
            });
            return filter;
        }

        @Bean
        FlywayMigrationStrategy enforceOnThisSchemaOnly() {
            return flyway -> {
                var jdbc = new JdbcTemplate(flyway.getConfiguration().getDataSource());
                String database = jdbc.queryForObject("SELECT DATABASE()", String.class);
                if (database == null || !database.matches("unimatelk_authb_live_[a-z0-9]+_disposable")) {
                    throw new IllegalStateException("Expected a dedicated AUTH-B enforcing schema");
                }
                flyway.migrate();
                jdbc.update("UPDATE auth_identity_cutover SET enforcement_at=UTC_TIMESTAMP(3) WHERE id=1 AND enforcement_at IS NULL");
                jdbc.update("""
                        INSERT IGNORE INTO users (id,email,name,role,status,auth_provider,password_hash,last_active_at,
                            verified_email,email_verified_at,email_verification_method)
                        VALUES (?,?,'Synthetic Staff','ADMIN','ACTIVE','LOCAL',?,UTC_TIMESTAMP(3),?,UTC_TIMESTAMP(3),'MAILBOX')
                        """, STAFF_ID, STAFF, new BCryptPasswordEncoder().encode(PASSWORD), STAFF);
                jdbc.update("INSERT IGNORE INTO auth_staff_approval (account_id) VALUES (?)", STAFF_ID);
            };
        }
    }

    @AfterAll
    static void cleanupMedia() throws Exception { B02MySqlIntegrationTest.cleanupUploadsDir(); }

    @Test
    void enrollmentResendAndConfirmationKeepCredentialControlWithMailboxHolder() throws Exception {
        recordMail();
        String email = email();
        try (var initiator = new Browser(); var recipient = new Browser()) {
            assertEquals(403, initiator.call("POST", "/api/auth/signup", Map.of("email", email), false).statusCode());
            initiator.expect(202, "POST", "/api/auth/signup",
                    Map.of("email", email.toUpperCase(), "name", "Initiator supplied", "password", PASSWORD));
            String first = nextToken(email);
            assertEquals(0L, count("SELECT COUNT(*) FROM users WHERE sign_in_email=?", email));
            initiator.expect(401, "GET", "/api/me", null);
            initiator.expect(202, "POST", "/api/auth/verification/resend", Map.of("email", email));
            waitFor(() -> count("SELECT COUNT(*) FROM auth_verification_challenge c JOIN auth_verification_family f ON f.id=c.family_id WHERE f.email=?", email) == 1L);
            allowReissue(email);
            initiator.expect(202, "POST", "/api/auth/verification/resend", Map.of("email", email));
            String second = nextToken(email);
            assertNotEquals(first, second);
            recipient.expect(401, "GET", "/api/auth/verification/confirm", null);
            assertEquals(403, recipient.call("POST", "/api/auth/verification/confirm",
                    Map.of("token", first, "name", "Mailbox owner", "password", REPLACEMENT), false).statusCode());
            recipient.expect(204, "POST", "/api/auth/verification/confirm",
                    Map.of("token", first, "name", "Mailbox owner", "password", REPLACEMENT));
            recipient.expect(401, "GET", "/api/me", null);
            recipient.expect(400, "POST", "/api/auth/verification/confirm",
                    Map.of("token", second, "name", "Second caller", "password", PASSWORD));
            recipient.expect(401, "POST", "/api/auth/login", Map.of("email", email, "password", PASSWORD));
            recipient.login(email, REPLACEMENT);
            assertEquals("Mailbox owner", recipient.get("/api/me").get("name").asString());
            assertEquals(1L, count("SELECT COUNT(*) FROM users WHERE sign_in_email=? AND verified_email=sign_in_email", email));
        }
    }

    @Test
    void migrationRequiresBaselineMailboxAndProofInCompletionBrowser() throws Exception {
        recordMail();
        String email = email();
        long id = seed(email, false);
        String oldGrant = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        jdbc.update("UPDATE users SET reset_token_digest=SHA2(?,256), reset_digest_expires_at=UTC_TIMESTAMP(3)+INTERVAL 10 MINUTE WHERE id=?",
                oldGrant, id);
        try (var first = new Browser(); var second = new Browser()) {
            first.expect(403, "POST", "/api/auth/login", Map.of("email", email, "password", PASSWORD));
            first.expect(400, "POST", "/api/auth/reset", Map.of("token", oldGrant, "newPassword", REPLACEMENT));
            first.expect(202, "POST", "/api/auth/forgot", Map.of("email", email));
            first.expect(202, "POST", "/api/auth/migration/prove", Map.of("email", email, "password", PASSWORD));
            assertNull(MAIL.poll(220, TimeUnit.MILLISECONDS));
            verifyNoInteractions(recoveryMailer);
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, id);
                jdbc.update("UPDATE users SET reset_token_digest=NULL, reset_digest_expires_at=NULL WHERE id=?", id);
                jdbc.update("INSERT INTO auth_legacy_recovery_barrier VALUES (?, UTC_TIMESTAMP(3))", id);
                jdbc.update("""
                        INSERT INTO auth_migration_baseline (account_id, email, baseline_version, captured_at, provenance_reference)
                        SELECT id, sign_in_email, credential_version, UTC_TIMESTAMP(3), 'synthetic fixture only' FROM users WHERE id=?
                        """, id);
            });
            first.expect(202, "POST", "/api/auth/migration/prove", Map.of("email", email, "password", PASSWORD));
            String token = nextToken(email);
            second.expect(400, "POST", "/api/auth/migration/complete", Map.of("token", token, "newPassword", REPLACEMENT));
            second.expect(202, "POST", "/api/auth/migration/prove", Map.of("email", email, "password", PASSWORD));
            second.expect(400, "POST", "/api/auth/migration/complete", Map.of("token", token, "newPassword", PASSWORD));
            second.expect(204, "POST", "/api/auth/migration/complete", Map.of("token", token, "newPassword", REPLACEMENT));
            first.expect(400, "POST", "/api/auth/migration/complete", Map.of("token", token, "newPassword", REPLACEMENT));
            second.expect(401, "GET", "/api/me", null);
            second.login(email, REPLACEMENT);
            assertEquals(id, second.get("/api/me").get("id").asLong());
            assertEquals(1L, count("SELECT credential_version FROM users WHERE id=?", id));
        }
    }

    @Test
    void concurrentConfirmationHasOneWinnerAndAnExpiredLinkFreesItsSlot() throws Exception {
        recordMail();
        String address = email();
        try (var first = new Browser(); var second = new Browser(); var workers = Executors.newFixedThreadPool(2)) {
            first.expect(202, "POST", "/api/auth/signup", Map.of("email", address));
            String expired = nextToken(address);
            jdbc.update("""
                    UPDATE auth_verification_challenge c JOIN auth_verification_family f ON c.family_id=f.id
                    SET c.issued_at=UTC_TIMESTAMP(3)-INTERVAL 25 HOUR, c.expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 HOUR
                    WHERE f.email=?
                    """, address);
            var expiredRequest = Map.of("name", "Mailbox owner", "token", expired, "password", PASSWORD);
            first.expect(400, "POST", "/api/auth/verification/confirm", expiredRequest);
            allowReissue(address);
            second.expect(202, "POST", "/api/auth/verification/resend", Map.of("email", address));
            var payload = Map.of("name", "Mailbox owner", "token", nextToken(address), "password", PASSWORD);
            var a = workers.submit(() -> first.call("POST", "/api/auth/verification/confirm", payload, true).statusCode());
            var b = workers.submit(() -> second.call("POST", "/api/auth/verification/confirm", payload, true).statusCode());
            assertEquals(List.of(204, 400), java.util.stream.Stream.of(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS)).sorted().toList());
            assertEquals(1L, count("SELECT COUNT(*) FROM users WHERE sign_in_email=?", address));
        }
    }

    @Test
    void mailAdmissionShedsExcessWorkAndDeliveryUncertaintyOccupiesTheSlot() throws Exception {
        String uncertain = email();
        String unsubmitted = email();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var observed = new LinkedBlockingQueue<String>();
        doAnswer(call -> {
            String address = call.getArgument(0);
            observed.add(address);
            if (uncertain.equals(address)) {
                started.countDown();
                if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Test did not release mail worker");
                throw new IOException("Synthetic ambiguous delivery outcome");
            }
            if (unsubmitted.equals(address)) throw new VerificationMailer.NeverSubmitted();
            return null;
        }).when(verificationMailer).send(anyString(), any());
        try (var browser = new Browser()) {
            browser.expect(202, "POST", "/api/auth/signup", Map.of("email", uncertain));
            assertTrue(started.await(3, TimeUnit.SECONDS));
            var queued = List.of(unsubmitted, email(), email(), email());
            try {
                for (String address : queued) browser.expect(202, "POST", "/api/auth/signup", Map.of("email", address));
                String rejected = email();
                browser.expect(202, "POST", "/api/auth/signup", Map.of("email", rejected));
                release.countDown();
                assertEquals(uncertain, observed.poll(3, TimeUnit.SECONDS));
                assertEquals(unsubmitted, observed.poll(3, TimeUnit.SECONDS));
                assertEquals(unsubmitted, observed.poll(3, TimeUnit.SECONDS));
                for (String address : queued.subList(1, queued.size())) assertEquals(address, observed.poll(3, TimeUnit.SECONDS));
                assertEquals(0L, count("SELECT COUNT(*) FROM auth_verification_address WHERE email=?", rejected));
                assertEquals(0L, liveChallengeCount(unsubmitted));
                assertEquals(1L, liveChallengeCount(uncertain));
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void challengeCapNeverInvalidatesTheFirstLink() throws Exception {
        recordMail();
        String address = email();
        try (var browser = new Browser()) {
            browser.expect(202, "POST", "/api/auth/signup", Map.of("email", address));
            String first = nextToken(address);
            for (int slot = 2; slot <= 4; slot++) {
                allowReissue(address);
                browser.expect(202, "POST", "/api/auth/verification/resend", Map.of("email", address));
                nextToken(address);
            }
            allowReissue(address);
            browser.expect(202, "POST", "/api/auth/verification/resend", Map.of("email", address));
            assertNull(MAIL.poll(250, TimeUnit.MILLISECONDS));
            assertEquals(4L, liveChallengeCount(address));
            browser.expect(204, "POST", "/api/auth/verification/confirm",
                    Map.of("name", "Mailbox owner", "token", first, "password", PASSWORD));
            assertEquals(0L, liveChallengeCount(address));
        }
    }

    @Test
    void workerLossPreservesItsChallengeAndTheReplacementWorkerStillDelivers() throws Exception {
        String lost = email();
        String later = email();
        var delivered = new LinkedBlockingQueue<String>();
        doAnswer(call -> {
            String address = call.getArgument(0);
            if (lost.equals(address)) throw new AssertionError("Synthetic mail worker lost after issuance");
            delivered.add(address);
            return null;
        }).when(verificationMailer).send(anyString(), any());
        try (var browser = new Browser()) {
            browser.expect(202, "POST", "/api/auth/signup", Map.of("email", lost));
            browser.expect(202, "POST", "/api/auth/signup", Map.of("email", later));
            assertEquals(later, delivered.poll(3, TimeUnit.SECONDS));
            assertEquals(1L, liveChallengeCount(lost));
            assertEquals(1L, liveChallengeCount(later));
        }
    }

    @Test
    void protectedMediaRemainsPrivateAndUnconfiguredGoogleReturnsToSignIn() throws Exception {
        try (var browser = new Browser()) {
            for (String path : List.of("/uploads/profile_1_123.png", "/uploads/profiles/1/profile-123.png",
                    "/uploads/chat/1/u1-123.png")) {
                browser.expect(401, "GET", path, null);
                assertEquals(401, browser.call("HEAD", path, null, false).statusCode());
            }
            for (String path : List.of("/oauth2/authorization/google", "/login/oauth2/code/google")) {
                var redirect = browser.call("GET", path, null, false);
                assertEquals(302, redirect.statusCode());
                var location = URI.create(redirect.headers().firstValue("Location").orElseThrow());
                assertEquals("/welcome/signin", location.getRawPath());
                assertEquals("google=unavailable", location.getRawQuery());
            }
        }
    }

    @Test
    void staffApprovalChangesAdvanceTheVersionAndOldSessionsCannotRevive() throws Exception {
        try (var staff = new Browser(); var fresh = new Browser()) {
            staff.login(STAFF, PASSWORD);
            staff.expect(200, "GET", "/api/admin/users", null);
            long before = count("SELECT credential_version FROM users WHERE id=?", STAFF_ID);
            try {
                changeStaffApproval(false);
                staff.expect(401, "GET", "/api/admin/users", null);
                assertEquals(before + 1, count("SELECT credential_version FROM users WHERE id=?", STAFF_ID));
            } finally {
                changeStaffApproval(true);
            }
            assertEquals(before + 2, count("SELECT credential_version FROM users WHERE id=?", STAFF_ID));
            staff.expect(401, "GET", "/api/admin/users", null);
            fresh.login(STAFF, PASSWORD);
            fresh.expect(200, "GET", "/api/admin/users", null);
        }
    }

    @Test
    void aPreferenceWriteWithStaleEvidenceCannotCommit() throws Exception {
        try (var browser = new Browser(); var work = Executors.newSingleThreadExecutor()) {
            String address = email();
            long id = seed(address, true);
            browser.login(address, PASSWORD);
            var admitted = new AtomicReference<java.util.concurrent.Future<HttpResponse<String>>>();
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                revoke(address);
                admitted.set(work.submit(() -> browser.call("PUT", "/api/my/prefs", Map.of("sleepSchedule", 3), true)));
                assertThrows(java.util.concurrent.TimeoutException.class, () -> admitted.get().get(150, TimeUnit.MILLISECONDS));
            });
            assertEquals(401, admitted.get().get(3, TimeUnit.SECONDS).statusCode());
            assertEquals(0L, count("SELECT COUNT(*) FROM preferences WHERE user_id=?", id));
        }
    }

    @Test
    void staleUploadRollsBackTheAttachmentAndPublishesNoReference() throws Exception {
        try (var browser = new Browser(); var work = Executors.newSingleThreadExecutor()) {
            String address = email();
            long id = seed(address, true);
            browser.login(address, PASSWORD);
            var staged = Path.of(appProps.getUploadsDir(), "profiles", Long.toString(id));
            var request = new AtomicReference<java.util.concurrent.Future<HttpResponse<String>>>();
            byte[] image = UploadTestSupport.image("png");
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                revoke(address);
                request.set(work.submit(() -> browser.upload(image)));
                try {
                    waitFor(() -> fileCount(staged) == 1);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    fail(interrupted);
                }
            });
            assertEquals(401, request.get().get(3, TimeUnit.SECONDS).statusCode());
            assertEquals(0L, fileCount(staged));
            assertEquals(0L, count("SELECT COUNT(*) FROM profiles WHERE user_id=?", id));
        }
    }

    @Test
    void completedPreferenceWriteRemainsCommittedWhenRevocationFollowsIt() throws Exception {
        try (var browser = new Browser(); var worker = Executors.newSingleThreadExecutor()) {
            String address = email();
            long id = seed(address, true);
            browser.login(address, PASSWORD);
            jdbc.update("INSERT INTO preferences (user_id,sleep_schedule) VALUES (?,2)", id);
            var committed = new TransactionTemplate(transactionManager).execute(status -> {
                jdbc.queryForObject("SELECT id FROM preferences WHERE user_id=? FOR UPDATE", Long.class, id);
                var writer = worker.submit(() -> browser.call("PUT", "/api/my/prefs", Map.of("sleepSchedule", 3), true));
                assertThrows(java.util.concurrent.TimeoutException.class, () -> writer.get(120, TimeUnit.MILLISECONDS));
                return writer;
            });
            assertEquals(200, committed.get(3, TimeUnit.SECONDS).statusCode());
            assertEquals(1, revoke(address));
            assertEquals(3L, count("SELECT sleep_schedule FROM preferences WHERE user_id=?", id));
            browser.expect(401, "GET", "/api/my/prefs", null);
        }
    }

    private static long fileCount(Path directory) {
        if (!Files.isDirectory(directory)) return 0;
        try (var files = Files.list(directory)) {
            return files.filter(Files::isRegularFile).count();
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private long liveChallengeCount(String address) {
        return count("""
                SELECT COUNT(*) FROM auth_verification_challenge c JOIN auth_verification_family f ON f.id=c.family_id
                WHERE f.email=? AND c.consumed_at IS NULL AND c.expires_at>UTC_TIMESTAMP(3)
                """, address);
    }

    private void changeStaffApproval(boolean approve) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, STAFF_ID);
            if (approve) jdbc.update("INSERT IGNORE INTO auth_staff_approval (account_id) VALUES (?)", STAFF_ID);
            else jdbc.update("DELETE FROM auth_staff_approval WHERE account_id=?", STAFF_ID);
        });
    }

    @Test
    void rawWebSocketAndSockJsWebSocketDeliverAuthorizedFrames() throws Exception {
        try (var sender = new Browser(); var receiver = new Browser()) {
            long room = loginPair(sender, receiver);
            for (boolean sockJs : List.of(false, true)) {
                var stomp = new B03MySqlIntegrationTest.Stomp(sockJs);
                try (stomp) {
                    String path = sockJs ? transportPath() + "/websocket" : "/ws/websocket";
                    stomp.socket = receiver.http.newWebSocketBuilder().header("Origin", origin())
                            .buildAsync(URI.create(origin().replace("http:", "ws:") + path), stomp).get(5, TimeUnit.SECONDS);
                    if (sockJs) assertEquals("o", stomp.events.poll(5, TimeUnit.SECONDS));
                    stomp.send(connectFrame());
                    stomp.await("CONNECTED");
                    stomp.send(subscribeFrame(room));
                    subscribed(receiver.email);
                    sender.send(room, "native transport " + sockJs);
                    assertEquals("native transport " + sockJs, stomp.message().get("content").asString());
                }
            }
        }
    }

    @Test
    void allHttpSendingTransportsDeliverAndBindToExactlyOneServletSession() throws Exception {
        try (var sender = new Browser(); var receiver = new Browser(); var otherSession = new Browser()) {
            long room = loginPair(sender, receiver);
            otherSession.login(receiver.email, PASSWORD);
            for (String transport : List.of("xhr", "xhr_streaming", "eventsource", "htmlfile")) {
                String path = transportPath();
                if (transport.equals("xhr")) {
                    assertEquals("o", receiver.expect(200, "POST", path + "/xhr", null).body().strip());
                    otherSession.expect(404, "POST", path + "/xhr_send", List.of(connectFrame()));
                    otherSession.expect(404, "POST", path + "/xhr", null);
                    receiver.expect(204, "POST", path + "/xhr_send", List.of(connectFrame()));
                    assertTrue(receiver.expect(200, "POST", path + "/xhr", null).body().contains("CONNECTED"));
                    receiver.expect(204, "POST", path + "/xhr_send", List.of(subscribeFrame(room)));
                    subscribed(receiver.email);
                    sender.send(room, "authorized xhr polling");
                    assertTrue(receiver.expect(200, "POST", path + "/xhr", null).body().contains("authorized xhr polling"));
                    continue;
                }
                String method = transport.equals("xhr_streaming") ? "POST" : "GET";
                String suffix = "/" + transport + (transport.equals("htmlfile") ? "?c=syntheticCallback" : "");
                var open = receiver.http.send(HttpRequest.newBuilder(URI.create(origin() + path + suffix))
                        .timeout(Duration.ofSeconds(5)).method(method, HttpRequest.BodyPublishers.noBody()).build(),
                        HttpResponse.BodyHandlers.ofInputStream());
                try (var body = open.body()) {
                    assertEquals(200, open.statusCode(), transport);
                    otherSession.expect(404, "POST", path + "/xhr_send", List.of(connectFrame()));
                    receiver.expect(204, "POST", path + "/xhr_send", List.of(connectFrame()));
                    readUntil(body, "CONNECTED");
                    receiver.expect(204, "POST", path + "/xhr_send", List.of(subscribeFrame(room)));
                    subscribed(receiver.email);
                    String message = "authorized " + transport;
                    sender.send(room, message);
                    readUntil(body, message);
                }
            }
        }
    }

    @Test
    void streamingRenewalUsesTheOriginalServletBinding() throws Exception {
        var handler = (SockJsHttpRequestHandler) stompMapping.getUrlMap().get("/ws/**");
        var sockJs = (AbstractSockJsService) handler.getSockJsService();
        int streamLimit = sockJs.getStreamBytesLimit();
        sockJs.setStreamBytesLimit(1);
        try (var sender = new Browser(); var receiver = new Browser(); var second = new Browser()) {
            long room = loginPair(sender, receiver);
            second.login(receiver.email, PASSWORD);
            String path = transportPath();
            openStreaming(receiver, path, room).close();
            second.expect(404, "POST", path + "/xhr_streaming", null);
            var renewal = receiver.http.send(HttpRequest.newBuilder(URI.create(origin() + path + "/xhr_streaming"))
                    .timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (var body = renewal.body()) {
                assertEquals(200, renewal.statusCode());
                sender.send(room, "protected message after renewal");
                readUntil(body, "protected message after renewal");
            }
        } finally {
            sockJs.setStreamBytesLimit(streamLimit);
        }
    }

    @Test
    void queuedPollingMessageCannotBeFlushedAfterUnnotifiedRevocationAndRestoration() throws Exception {
        try (var sender = new Browser(); var receiver = new Browser()) {
            long room = loginPair(sender, receiver);
            String path = transportPath();
            receiver.expect(200, "POST", path + "/xhr", null);
            receiver.expect(204, "POST", path + "/xhr_send", List.of(connectFrame()));
            receiver.expect(200, "POST", path + "/xhr", null);
            receiver.expect(204, "POST", path + "/xhr_send", List.of(subscribeFrame(room)));
            subscribed(receiver.email);
            sender.send(room, "protected pending poll message");
            // Revocation by the authoritative store deliberately emits no application notification.
            Thread.sleep(150);
            jdbc.update("UPDATE users SET status='TEMP_BLOCKED',credential_version=credential_version+1 WHERE sign_in_email=?", receiver.email);
            var denied = receiver.expect(401, "POST", path + "/xhr", null);
            assertFalse(denied.body().contains("protected pending poll message"));
            jdbc.update("UPDATE users SET status='ACTIVE',credential_version=credential_version+1 WHERE sign_in_email=?", receiver.email);
            receiver.expect(401, "GET", "/api/me", null);
            receiver.expect(401, "POST", path + "/xhr_send", List.of(subscribeFrame(room)));
            try (var newSession = new Browser()) {
                newSession.login(receiver.email, PASSWORD);
                newSession.expect(404, "POST", path + "/xhr", null);
            }
        }
    }

    @Test
    void deliveryFirstFencesTheRealStreamingWriteAgainstRevocation() throws Exception {
        try (var sender = new Browser(); var receiver = new Browser(); var work = Executors.newSingleThreadExecutor()) {
            long room = loginPair(sender, receiver);
            String path = transportPath();
            try (var stream = openStreaming(receiver, path, room)) {
                String marker = "pending delivery-first marker";
                var gate = new WriteGate(path, marker);
                transportProbe.gate.set(gate);
                sender.send(room, marker);
                assertTrue(gate.arrived.await(4, TimeUnit.SECONDS), "Delivery did not attain the actual response output stream");
                var busy = assertThrows(UncategorizedSQLException.class, () -> new TransactionTemplate(transactionManager)
                        .executeWithoutResult(status -> jdbc.queryForObject(
                                "SELECT id FROM users WHERE sign_in_email=? FOR UPDATE NOWAIT", Long.class, receiver.email)));
                assertEquals(3572, busy.getSQLException().getErrorCode());
                long start = System.nanoTime();
                var revoke = work.submit(() -> revoke(receiver.email));
                try {
                    assertThrows(java.util.concurrent.TimeoutException.class, () -> revoke.get(35, TimeUnit.MILLISECONDS));
                } finally {
                    gate.resume.countDown();
                }
                readUntil(stream, marker);
                assertEquals(1, revoke.get(3, TimeUnit.SECONDS));
                System.out.printf("AUTH-B delivery-first exclusive lock wait: %d ms%n", elapsedMs(start));
            } finally {
                transportProbe.gate.set(null);
            }
        }
    }

    @Test
    void revocationFirstRejectsQueuedOutboundStreamingEvenWithNoCloseNotification() throws Exception {
        try (var sender = new Browser(); var receiver = new Browser()) {
            long room = loginPair(sender, receiver);
            String path = transportPath();
            try (var stream = openStreaming(receiver, path, room)) {
                String marker = "pending revocation-first marker";
                var gate = new WriteGate(path, marker);
                transportProbe.gate.set(gate);
                new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                    revoke(receiver.email);
                    broker.convertAndSend("/topic/rooms/" + room, (Object) Map.of("content", marker));
                    try {
                        assertFalse(gate.arrived.await(120, TimeUnit.MILLISECONDS));
                    } catch (InterruptedException interruption) {
                        Thread.currentThread().interrupt();
                        fail(interruption);
                    }
                });
                assertFalse(gate.arrived.await(300, TimeUnit.MILLISECONDS));
                receiver.expect(401, "POST", path + "/xhr_send", List.of(subscribeFrame(room)));
            } finally {
                transportProbe.gate.set(null);
            }
        }
    }

    @Test
    void stalledStreamingSocketHasABoundedHandoffAndReleasesTheAccountLock() throws Exception {
        try (var sender = new Browser(); var receiver = new Browser(); var socket = new Socket()) {
            long room = loginPair(sender, receiver);
            String path = transportPath();
            socket.setReceiveBufferSize(1024);
            socket.setSoTimeout(5000);
            socket.connect(new InetSocketAddress("127.0.0.1", port));
            String cookie = receiver.cookies.getCookieStore().getCookies().stream()
                    .filter(entry -> entry.getName().equals("JSESSIONID")).findFirst().orElseThrow().toString();
            String request = "POST " + path + "/xhr_streaming HTTP/1.1\r\nHost: 127.0.0.1:" + port
                    + "\r\nCookie: " + cookie + "\r\nContent-Length: 0\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            readUntil(socket.getInputStream(), "HTTP/1.1 200");
            receiver.expect(204, "POST", path + "/xhr_send", List.of(connectFrame()));
            readUntil(socket.getInputStream(), "CONNECTED");
            receiver.expect(204, "POST", path + "/xhr_send", List.of(subscribeFrame(room)));
            subscribed(receiver.email);

            var slow = new SlowProbe(path);
            transportProbe.slow.set(slow);
            try {
                String content = "synthetic slow-reader " + "\u0001".repeat(1900) + " end";
                for (int index = 0; index < 64 && slow.failed.isEmpty(); index++) sender.send(room, content);
                Long writeMs = slow.failed.poll(5, TimeUnit.SECONDS);
                assertNotNull(writeMs, "Expected a timed-out socket write after " + slow.bytes.get() + " attempted bytes");
                assertTrue(writeMs >= 150 && writeMs < 2000, "Measured handoff cancellation was " + writeMs + " ms");
                long started = System.nanoTime();
                assertEquals(1, revoke(receiver.email));
                long lockMs = elapsedMs(started);
                assertTrue(lockMs < 1000, "Account lock remained held for " + lockMs + " ms");
                System.out.printf("AUTH-B slow-reader failed write: %d ms, exclusive lock after failure: %d ms%n", writeMs, lockMs);
            } finally {
                transportProbe.slow.set(null);
            }
        }
    }

    @Test
    void liveSubscriptionCapUnsubscribeAndDisconnectBoundTheActualBrokerRegistry() throws Exception {
        try (var sender = new Browser(); var receiver = new Browser()) {
            long room = loginPair(sender, receiver);
            try (var stomp = connectRaw(receiver)) {
                for (int index = 0; index < 8; index++) stomp.send(subscribeFrame(room).replace("id:room", "id:slot-" + index));
                waitFor(() -> brokerSubscriptions(room) == 8);
                stomp.send("UNSUBSCRIBE\nid:slot-0\n\n\0");
                waitFor(() -> brokerSubscriptions(room) == 7);
                stomp.send(subscribeFrame(room));
                waitFor(() -> brokerSubscriptions(room) == 8);
                stomp.send(subscribeFrame(room).replace("id:room", "id:over-cap"));
                assertTrue(stomp.events.poll(5, TimeUnit.SECONDS).startsWith("ERROR"));
                waitFor(() -> brokerSubscriptions(room) == 0);
            }
            try (var fresh = connectRaw(receiver)) {
                fresh.send(subscribeFrame(room));
                waitFor(() -> brokerSubscriptions(room) == 1);
                sender.send(room, "delivery after reconnect");
                assertEquals("delivery after reconnect", fresh.message().get("content").asString());
            }
            waitFor(() -> brokerSubscriptions(room) == 0);
        }
    }

    @Test
    void saturatedBrokerWithMultipleClientsLeavesRoomForRevocationAndRecovery() throws Exception {
        try (var sender = new Browser(); var viewer = new Browser(); var parallel = new Browser()) {
            long room = loginPair(sender, viewer);
            parallel.login(viewer.email, PASSWORD);
            String path = transportPath();
            try (var stream = openStreaming(viewer, path, room); var other = connectRaw(parallel)) {
                other.send(subscribeFrame(room));
                waitFor(() -> brokerSubscriptions(room) == 2);
                var gate = new WriteGate(path, "multi-client in-flight frame");
                var releasePool = new CountDownLatch(1);
                transportProbe.gate.set(gate);
                try {
                    sender.send(room, gate.marker());
                    assertTrue(gate.arrived().await(3, TimeUnit.SECONDS));
                    other.message();
                    fillPool(brokerPool("inbound"), releasePool, 0);
                    fillPool(brokerPool("outbound"), releasePool, 1);
                    other.send("SEND\ndestination:/app/chat.send/" + room
                            + "\ncontent-type:application/json\n\n{\"content\":\"rejected before persistence\"}\0");
                    assertTrue(other.events.poll(3, TimeUnit.SECONDS).startsWith("ERROR"));
                    long start = System.nanoTime();
                    new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                            jdbc.update("UPDATE users SET credential_version=credential_version+1 WHERE sign_in_email=?", sender.email));
                    long revokeMs = elapsedMs(start);
                    var source = applicationContext.getBean(com.zaxxer.hikari.HikariDataSource.class);
                    int connections = source.getHikariPoolMXBean().getActiveConnections();
                    long rejected = count("SELECT COUNT(*) FROM messages WHERE room_id=? AND content=?", room, "rejected before persistence");
                    assertEquals(0, rejected);
                    broker.convertAndSend("/topic/rooms/" + room, (Object) Map.of("content", "outbound overload marker"));
                    waitFor(() -> brokerSubscriptions(room) == 0);
                    Object admission = applicationContext.getBean("chatBrokerAdmission");
                    var authorizers = (java.util.concurrent.atomic.AtomicInteger) org.springframework.test.util.ReflectionTestUtils.getField(admission, "peak");
                    var writers = (java.util.concurrent.atomic.AtomicInteger) org.springframework.test.util.ReflectionTestUtils.getField(
                            applicationContext.getBean("chatDeliveryFence"), "peak");
                    assertTrue(authorizers.get() <= 4 && writers.get() <= 4);
                    System.out.printf("FU01 multi-client peak authorization=%d final writes=%d, queues=%d/%d, "
                                    + "active pool connections=%d, unrelated revocation=%d ms%n", authorizers.get(), writers.get(),
                            brokerPool("inbound").getQueue().size(), brokerPool("outbound").getQueue().size(), connections, revokeMs);
                } finally {
                    transportProbe.gate.set(null);
                    gate.resume().countDown();
                    releasePool.countDown();
                }
            }
            awaitOutboundDrain();
            try (var freshSender = new Browser(); var freshViewer = new Browser()) {
                freshSender.login(sender.email, PASSWORD);
                freshViewer.login(viewer.email, PASSWORD);
                try (var restored = connectRaw(freshViewer)) {
                    restored.send(subscribeFrame(room));
                    waitFor(() -> brokerSubscriptions(room) == 1);
                    freshSender.send(room, "delivery after broker overload");
                    assertEquals("delivery after broker overload", restored.message().get("content").asString());
                }
            }
            waitFor(() -> brokerSubscriptions(room) == 0);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void revokedNativeTransportClosesAfterCleanupWorkerResumesWithoutPeerClose(boolean sockJs) throws Exception {
        var guard = applicationContext.getBean(com.unimatelk.config.ChatOutboundAuthorization.class);
        var cleanup = (java.util.concurrent.ScheduledThreadPoolExecutor) org.springframework.test.util.ReflectionTestUtils
                .getField(guard, "cleanup");
        var permits = (java.util.concurrent.Semaphore) org.springframework.test.util.ReflectionTestUtils
                .getField(guard, "capacity");
        var pending = (java.util.Set<?>) org.springframework.test.util.ReflectionTestUtils.getField(guard, "pendingClose");
        int before = permits.availablePermits();
        try (var sender = new Browser(); var viewer = new Browser(); var socket = new Socket()) {
            long room = loginPair(sender, viewer);
            socket.setSoTimeout(3000);
            socket.connect(new InetSocketAddress("127.0.0.1", port));
            String endpoint = sockJs ? transportPath() + "/websocket" : "/ws/websocket";
            socketRequest(socket, viewer, "GET", endpoint,
                    "Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n"
                            + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nOrigin: " + origin() + "\r\n");
            readUntil(socket.getInputStream(), "\r\n\r\n");
            if (sockJs) assertEquals("o", serverFrame(socket));
            websocketText(socket, sockJs ? JSON.writeValueAsString(List.of(connectFrame())) : connectFrame());
            assertTrue(serverFrame(socket).contains("CONNECTED"));
            websocketText(socket, sockJs ? JSON.writeValueAsString(List.of(subscribeFrame(room))) : subscribeFrame(room));

            try (var departing = connectRaw(viewer)) {
                departing.send(subscribeFrame(room));
                waitFor(() -> brokerSubscriptions(room) == 2);
                assertEquals(before - 2, permits.availablePermits());
                var occupied = new CountDownLatch(1);
                var resumed = new CountDownLatch(1);
                cleanup.execute(() -> {
                    occupied.countDown();
                    try {
                        resumed.await(4, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
                assertTrue(occupied.await(2, TimeUnit.SECONDS));
                try {
                    long accountId = count("SELECT id FROM users WHERE sign_in_email=?", viewer.email);
                    new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                        revoke(viewer.email);
                        long version = count("SELECT credential_version FROM users WHERE id=?", accountId);
                        var event = new com.unimatelk.security.AccountRevocation(accountId, version);
                        for (int repeat = 0; repeat < 32; repeat++) applicationContext.publishEvent(event);
                    });
                    assertEquals(0, brokerSubscriptions(room));
                    assertEquals(2, pendingCount(pending));
                    assertEquals(1, cleanup.getQueue().size());

                    departing.socket.abort();
                    assertTrue(pendingCount(pending) >= 1 && pendingCount(pending) <= 2);

                    broker.convertAndSend("/topic/rooms/" + room,
                            (Object) Map.of("content", "protected while cleanup is deferred"));
                    socket.setSoTimeout(120);
                    assertThrows(java.net.SocketTimeoutException.class, () -> socket.getInputStream().read());
                    socket.setSoTimeout(2500);
                    long start = System.nanoTime();
                    resumed.countDown();
                    socket.getInputStream().readAllBytes(); // This peer never sends a WebSocket close frame.
                    long eof = elapsedMs(start);
                    waitFor(() -> permits.availablePermits() == before && pendingCount(pending) == 0);
                    long recovered = elapsedMs(start);
                    assertTrue(recovered < 2000, "Cleanup recovery took " + recovered + " ms");
                    waitFor(() -> cleanup.getQueue().isEmpty());
                    assertEquals(before, permits.availablePermits());
                    System.out.printf("FU02 %s passive-peer EOF=%d ms permit recovery=%d ms; 32 notifications, "
                            + "peak pending=2, scheduled sweeps=1%n", sockJs ? "SockJS WebSocket" : "raw WebSocket",
                            eof, recovered);
                } finally {
                    resumed.countDown();
                }
            }
        }
    }

    private static int pendingCount(java.util.Set<?> pending) {
        synchronized (pending) { return pending.size(); }
    }

    private static String serverFrame(Socket socket) throws IOException {
        var input = new java.io.DataInputStream(socket.getInputStream());
        int opcode = input.readUnsignedByte();
        assertEquals(1, opcode & 0x0f);
        int length = input.readUnsignedByte();
        if (length == 126) length = input.readUnsignedShort();
        assertTrue(length < 8192);
        return new String(input.readNBytes(length), StandardCharsets.UTF_8);
    }

    private B03MySqlIntegrationTest.Stomp connectRaw(Browser browser) throws Exception {
        var stomp = new B03MySqlIntegrationTest.Stomp(false);
        stomp.socket = browser.http.newWebSocketBuilder().header("Origin", origin())
                .buildAsync(URI.create(origin().replace("http:", "ws:") + "/ws/websocket"), stomp).get(5, TimeUnit.SECONDS);
        stomp.send(connectFrame());
        stomp.await("CONNECTED");
        return stomp;
    }

    private int brokerSubscriptions(long room) {
        var headers = org.springframework.messaging.simp.SimpMessageHeaderAccessor.create(
                org.springframework.messaging.simp.SimpMessageType.MESSAGE);
        headers.setDestination("/topic/rooms/" + room);
        return simpleBroker.getSubscriptionRegistry().findSubscriptions(
                        org.springframework.messaging.support.MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders()))
                .values().stream().mapToInt(List::size).sum();
    }

    private static void fillPool(java.util.concurrent.ThreadPoolExecutor pool, CountDownLatch release, int occupied)
            throws InterruptedException {
        int additional = pool.getMaximumPoolSize() - occupied;
        var starting = new CountDownLatch(additional);
        for (int index = 0; index < additional; index++) pool.execute(() -> {
            starting.countDown();
            try {
                release.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(starting.await(1, TimeUnit.SECONDS));
        int queued = pool.getQueue().remainingCapacity();
        for (int index = 0; index < queued; index++) pool.execute(() -> {});
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"raw", "websocket", "xhr", "eventsource", "htmlfile"})
    void remainingSendingTransportsHonorTheDeadlineUnderRealBackpressure(String transport) throws Exception {
        try (var sender = new Browser(); var receiver = new Browser(); var socket = new Socket()) {
            long room = loginPair(sender, receiver);
            String path = transportPath();
            socket.setReceiveBufferSize(1024);
            socket.setSoTimeout(5000);
            socket.connect(new InetSocketAddress("127.0.0.1", port));
            var meter = timeoutMeter();
            meter.set(null);
            boolean nativeSocket = transport.equals("raw") || transport.equals("websocket");
            boolean polling = transport.equals("xhr");
            if (nativeSocket) {
                var endpoint = transport.equals("raw") ? "/ws/websocket" : path + "/websocket";
                socketRequest(socket, receiver, "GET", endpoint,
                        "Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\n"
                        + "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nOrigin: " + origin() + "\r\n");
                readUntil(socket.getInputStream(), "HTTP/1.1 101");
                websocketText(socket, transport.equals("raw") ? connectFrame() : JSON.writeValueAsString(List.of(connectFrame())));
                readUntil(socket.getInputStream(), "CONNECTED");
                websocketText(socket, transport.equals("raw") ? subscribeFrame(room) : JSON.writeValueAsString(List.of(subscribeFrame(room))));
            } else if (polling) {
                assertEquals("o", receiver.expect(200, "POST", path + "/xhr", null).body().strip());
                receiver.expect(204, "POST", path + "/xhr_send", List.of(connectFrame()));
                assertTrue(receiver.expect(200, "POST", path + "/xhr", null).body().contains("CONNECTED"));
                receiver.expect(204, "POST", path + "/xhr_send", List.of(subscribeFrame(room)));
            } else {
                String query = transport.equals("htmlfile") ? "?c=syntheticCallback" : "";
                socketRequest(socket, receiver, "GET", path + "/" + transport + query, "");
                readUntil(socket.getInputStream(), "HTTP/1.1 200");
                receiver.expect(204, "POST", path + "/xhr_send", List.of(connectFrame()));
                readUntil(socket.getInputStream(), "CONNECTED");
                receiver.expect(204, "POST", path + "/xhr_send", List.of(subscribeFrame(room)));
            }
            subscribed(receiver.email);

            // Use the ordinary REST persistence path and stop reading the receiving connection.
            String content = "synthetic-" + transport + " " + String.valueOf((char) 1).repeat(1900) + " end";
            int messages = polling ? 12 : 64;
            for (int index = 0; index < messages && meter.get() == null; index++) sender.send(room, content);
            if (polling) {
                awaitOutboundDrain();
                socketRequest(socket, receiver, "POST", path + "/xhr", "");
            }
            waitFor(() -> meter.get() != null);
            var timeout = meter.get();
            assertEquals(socket.getLocalPort(), org.springframework.test.util.ReflectionTestUtils.getField(timeout, "remotePort"));
            long ms = (Long) org.springframework.test.util.ReflectionTestUtils.getField(timeout, "elapsedMs");
            long closed = (Long) org.springframework.test.util.ReflectionTestUtils.getField(timeout, "closedMs");
            long start = System.nanoTime();
            assertEquals(1, revoke(receiver.email));
            long lock = elapsedMs(start);
            assertTrue(closed < 850, "Physical close: " + closed);
            assertTrue(ms >= 150 && ms < 1050, "Measured write: " + ms);
            assertTrue(lock < 1000, "Exclusive lock wait: " + lock);
            System.out.printf("FU01 %s physical close %d ms, write timeout %d ms, exclusive lock %d ms%n", transport, closed, ms, lock);
        }
    }

    @SuppressWarnings("unchecked")
    private AtomicReference<Object> timeoutMeter() {
        return (AtomicReference<Object>) org.springframework.test.util.ReflectionTestUtils.getField(
                applicationContext.getBean("chatDeliveryFence"), "lastTimeout");
    }

    private java.util.concurrent.ThreadPoolExecutor brokerPool(String direction) {
        return (java.util.concurrent.ThreadPoolExecutor) org.springframework.test.util.ReflectionTestUtils.getField(
                applicationContext.getBean("chatBrokerAdmission"), direction);
    }

    private void awaitOutboundDrain() throws InterruptedException {
        var executor = brokerPool("outbound");
        waitFor(() -> executor.getQueue().isEmpty() && executor.getActiveCount() == 0);
    }

    private void socketRequest(Socket socket, Browser browser, String method, String path, String extra) throws IOException {
        String cookie = browser.cookies.getCookieStore().getCookies().stream()
                .filter(entry -> entry.getName().equals("JSESSIONID")).findFirst().orElseThrow().toString();
        String request = method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nCookie: "
                + cookie + "\r\nContent-Length: 0\r\n" + extra + "\r\n";
        socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
    }

    private static void websocketText(Socket socket, String message) throws IOException {
        byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
        if (bytes.length >= 126) throw new IllegalArgumentException("Expected a short test frame");
        byte[] mask = new byte[4];
        new java.security.SecureRandom().nextBytes(mask);
        var output = socket.getOutputStream();
        output.write(0x81);
        output.write(0x80 | bytes.length);
        output.write(mask);
        for (int index = 0; index < bytes.length; index++) bytes[index] ^= mask[index % mask.length];
        output.write(bytes);
        output.flush();
    }

    private int revoke(String address) {
        return jdbc.update("UPDATE users SET status='TEMP_BLOCKED',credential_version=credential_version+1 WHERE sign_in_email=?", address);
    }

    private InputStream openStreaming(Browser browser, String path, long room) throws Exception {
        var stream = browser.http.send(HttpRequest.newBuilder(URI.create(origin() + path + "/xhr_streaming"))
                .timeout(Duration.ofSeconds(5)).POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, stream.statusCode());
        try {
            browser.expect(204, "POST", path + "/xhr_send", List.of(connectFrame()));
            readUntil(stream.body(), "CONNECTED");
            browser.expect(204, "POST", path + "/xhr_send", List.of(subscribeFrame(room)));
            subscribed(browser.email);
            return stream.body();
        } catch (Exception | AssertionError failure) {
            stream.body().close();
            throw failure;
        }
    }

    private static long elapsedMs(long started) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started); }

    private record WriteGate(String path, String marker, CountDownLatch arrived, CountDownLatch resume) {
        WriteGate(String path, String marker) { this(path, marker, new CountDownLatch(1), new CountDownLatch(1)); }
    }

    private record SlowProbe(String path, LinkedBlockingQueue<Long> failed, java.util.concurrent.atomic.AtomicLong bytes) {
        SlowProbe(String path) { this(path, new LinkedBlockingQueue<>(), new java.util.concurrent.atomic.AtomicLong()); }
    }

    static final class TransportProbe {
        final AtomicReference<WriteGate> gate = new AtomicReference<>();
        final AtomicReference<SlowProbe> slow = new AtomicReference<>();

        void observe(String path, byte[] bytes, int start, int size, WriteAction action) throws IOException {
            var target = slow.get();
            if (target != null && path.startsWith(target.path())) target.bytes().addAndGet(size);
            var hold = gate.get();
            if (hold != null && path.startsWith(hold.path())
                    && new String(bytes, start, size, StandardCharsets.UTF_8).contains(hold.marker())) {
                hold.arrived().countDown();
                try {
                    if (!hold.resume().await(2, TimeUnit.SECONDS)) throw new IOException("Test did not release the write");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
            }
            flush(path, action);
        }

        void flush(String path, WriteAction action) throws IOException {
            long started = System.nanoTime();
            try {
                action.run();
            } catch (IOException failed) {
                var target = slow.get();
                if (target != null && path.startsWith(target.path())) target.failed().add(elapsedMs(started));
                throw failed;
            }
        }
    }

    @FunctionalInterface
    private interface WriteAction { void run() throws IOException; }

    private long loginPair(Browser a, Browser b) throws Exception {
        String first = email();
        String second = email();
        long alice = seed(first, true);
        long bob = seed(second, true);
        a.login(first, PASSWORD);
        b.login(second, PASSWORD);
        jdbc.update("INSERT INTO chat_rooms () VALUES ()");
        long room = count("SELECT MAX(id) FROM chat_rooms");
        jdbc.update("INSERT INTO chat_members (room_id,user_id) VALUES (?,?), (?,?)", room, alice, room, bob);
        return room;
    }

    private long seed(String email, boolean verified) {
        jdbc.update("""
                INSERT INTO users (email,name,role,status,auth_provider,password_hash,last_active_at,
                    verified_email,email_verified_at,email_verification_method)
                VALUES (?, 'Synthetic student', 'STUDENT','ACTIVE','LOCAL',?,UTC_TIMESTAMP(3),?,
                    CASE WHEN ? THEN UTC_TIMESTAMP(3) END, CASE WHEN ? THEN 'MAILBOX' END)
                """, email, new BCryptPasswordEncoder().encode(PASSWORD), verified ? email : null, verified, verified);
        return count("SELECT id FROM users WHERE sign_in_email=?", email);
    }

    private void allowReissue(String email) {
        jdbc.update("UPDATE auth_verification_address SET last_issued_at=UTC_TIMESTAMP(3)-INTERVAL 61 SECOND WHERE email=?", email);
    }

    private void recordMail() throws Exception {
        MAIL.clear();
        doAnswer(call -> {
            MAIL.add(new Mail(call.getArgument(0), call.getArgument(1)));
            return null;
        }).when(verificationMailer).send(anyString(), any());
    }

    private static String nextToken(String email) throws InterruptedException {
        var mail = MAIL.poll(5, TimeUnit.SECONDS);
        assertNotNull(mail, "Expected synthetic mail");
        assertEquals(email, mail.email());
        assertEquals("synthetic.example.invalid", mail.link().getHost());
        assertNull(mail.link().getQuery());
        return mail.link().getFragment().substring("token=".length());
    }

    private long count(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }
    private String origin() { return "http://127.0.0.1:" + port; }
    private static String email() { return "authb-" + UUID.randomUUID() + "@example.invalid"; }
    private static String transportPath() { return "/ws/001/" + UUID.randomUUID().toString().replace("-", ""); }
    private static String connectFrame() { return "CONNECT\naccept-version:1.2\nhost:localhost\nheart-beat:0,0\n\n\0"; }
    private static String subscribeFrame(long room) { return "SUBSCRIBE\nid:room\ndestination:/topic/rooms/" + room + "\n\n\0"; }

    private void subscribed(String email) throws InterruptedException {
        waitFor(() -> {
            var user = subscriptions.getUser(email);
            return user != null && user.getSessions().stream().anyMatch(session -> !session.getSubscriptions().isEmpty());
        });
        // The ordered inbound registration has completed before the following REST send.
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(20);
        assertTrue(condition.getAsBoolean(), "Timed out waiting for application state");
    }

    private static void readUntil(InputStream stream, String expected) throws Exception {
        var task = new java.util.concurrent.FutureTask<>(() -> {
            var captured = new StringBuilder();
            for (int b; (b = stream.read()) >= 0 && captured.length() < 64 * 1024;) {
                captured.append((char) b);
                if (captured.indexOf(expected) >= 0) return true;
            }
            return false;
        });
        Thread.ofVirtual().start(task);
        assertTrue(task.get(5, TimeUnit.SECONDS), "Expected stream content " + expected);
    }

    private final class Browser implements AutoCloseable {
        private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        private final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .connectTimeout(Duration.ofSeconds(3)).build();
        private String email;

        private void login(String address, String password) throws Exception {
            expect(200, "POST", "/api/auth/login", Map.of("email", address, "password", password));
            email = address;
        }

        private void send(long room, String content) throws Exception {
            expect(201, "POST", "/api/chat/rooms/" + room + "/messages", Map.of("content", content));
        }

        private JsonNode get(String path) throws Exception { return JSON.readTree(expect(200, "GET", path, null).body()); }

        private HttpResponse<String> expect(int status, String method, String path, Object payload) throws Exception {
            var response = call(method, path, payload, !method.equals("GET") && !path.startsWith("/ws/"));
            assertEquals(status, response.statusCode(), method + " " + path);
            return response;
        }

        private HttpResponse<String> call(String method, String path, Object payload, boolean csrf) throws Exception {
            var request = HttpRequest.newBuilder(URI.create(origin() + path)).timeout(Duration.ofSeconds(5));
            if (csrf) {
                var token = get("/api/csrf");
                request.header(token.get("headerName").asString(), token.get("token").asString());
            }
            if (payload != null) request.header("Content-Type", "application/json");
            return http.send(request.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload), StandardCharsets.UTF_8)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        private HttpResponse<String> upload(byte[] image) throws Exception {
            var csrf = get("/api/csrf");
            String boundary = "synthetic-authb-boundary";
            var body = new java.io.ByteArrayOutputStream();
            body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"photo.png\"\r\n"
                    + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            body.write(image);
            body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
            return http.send(HttpRequest.newBuilder(URI.create(origin() + "/api/profile/me/profile-photo"))
                    .timeout(Duration.ofSeconds(5)).header(csrf.get("headerName").asString(), csrf.get("token").asString())
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(), HttpResponse.BodyHandlers.ofString());
        }

        @Override public void close() { http.close(); }
    }
}

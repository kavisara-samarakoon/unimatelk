package com.unimatelk.integration;

import com.unimatelk.support.StaffMfaTestFixtures;
import com.unimatelk.api.AdminReportController;
import com.unimatelk.config.AppProps;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.ModerationCase;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.SafetyService;
import com.unimatelk.identity.AccountClosure;
import com.unimatelk.identity.AccountSecurity;
import com.unimatelk.identity.VerificationMailer;
import com.unimatelk.recovery.RecoveryMailer;
import com.unimatelk.support.TestAccountSessions;
import com.unimatelk.support.UploadTestSupport;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;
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
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "app.identity.mode=enforcing",
        "app.identity.base-url=https://synthetic.example.invalid", "app.identity.login-source=250",
        "app.identity.login-global=300", "app.identity.login-key=80",
        "app.identity.reenrollment.active-key=1",
        "app.identity.reenrollment.keys=1:c3ludGhldGljLWFjYy1jLXRlc3Qta2V5LW9ubHktMzItYnl0ZXM=",
        "app.identity.confirm-source=100", "app.identity.mail-source=100", "app.identity.proof-source=100", "app.identity.mail-queue=4",
        "app.identity.email-change-link-source=100", "app.identity.email-change-notice-source=100",
        "app.identity.transport-write-ms=750", "app.identity.transport-stream-bytes=1048576",
        "app.approved-admin-account-ids=195001",
        "server.shutdown=immediate",
        "app.recovery.enabled=true", "app.recovery.base-url=https://synthetic.example.invalid",
        "spring.jpa.show-sql=false", "logging.level.org.flywaydb=INFO"
})
@ContextConfiguration(initializers = B02MySqlIntegrationTest.DisposableDatabaseGuard.class)
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "UNIMATELK_AUTHB_ENFORCING_TEST", matches = "true")
@Import({AuthBMySqlIntegrationTest.CutoverFixture.class, StaffMfaTestFixtures.VerifiedFactors.class})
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
    @MockitoSpyBean JdbcClient auditJdbc;
    @Autowired AccountSecurity accountSecurity;
    @Autowired AccountClosure accountClosure;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired AdminReportController adminReportController;
    @Autowired CurrentUserService currentUser;
    @Autowired SafetyService safety;
    @PersistenceContext EntityManager entityManager;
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

    private static final String EMAIL_CHANGE = "/api/auth/email-change";
    private static final String DELETE_ACCOUNT = "/api/auth/account-deletion/local";
    private static final String AVAILABILITY = "/api/my/roommate-availability";
    private static final Map<String, String> SEEKING = Map.of("state", "SEEKING");
    private static final Map<String, String> PAUSED = Map.of("state", "PAUSED");
    private static final Map<String, String> ROOMMATE = Map.of("purpose", "ROOMMATE");

    @Test
    void roommatePauseGatesSearchAndPendingRequestsWhilePreservingSocialAndChat() throws Exception {
        String campus = UUID.randomUUID().toString();
        String address = email();
        String peerAddress = email();
        String friendAddress = email();
        long id = seedRoommate(address, campus, "MALE");
        long peerId = seedRoommate(peerAddress, campus, "MALE");
        long friendId = seedRoommate(friendAddress, campus, "FEMALE");
        try (var student = new Browser(); var peer = new Browser(); var friend = new Browser(); var fresh = new Browser()) {
            student.login(address, PASSWORD);
            peer.login(peerAddress, PASSWORD);
            friend.login(friendAddress, PASSWORD);
            assertEquals("SEEKING", student.get(AVAILABILITY).get("state").asString());
            var feed = student.get("/api/matches/feed?keyword=" + campus);
            assertEquals(1, feed.get("total").asInt());
            assertEquals(peerId, feed.get("items").get(0).get("userId").asLong());
            assertEquals(100, feed.get("items").get(0).get("matchPercent").asInt());
            assertEquals(3, student.get("/api/matches/explain/" + peerId).get("comparablePreferenceCount").asInt());
            student.expect(400, "POST", "/api/requests/" + friendId, ROOMMATE);

            long version = credentialVersion(id);
            student.expect(200, "PUT", AVAILABILITY, PAUSED);
            assertEquals(version, credentialVersion(id));
            assertEquals(id, student.get("/api/me").get("id").asLong());
            assertEquals(3, student.get("/api/my/prefs").get("sleepSchedule").asInt());
            fresh.login(address, PASSWORD);
            assertEquals("PAUSED", fresh.get(AVAILABILITY).get("state").asString());
            assertTrue(student.get("/api/matches/feed").get("roommateSearchPaused").asBoolean());
            assertEquals(0, peer.get("/api/matches/feed").get("total").asInt());
            student.expect(400, "GET", "/api/matches/explain/" + peerId, null);
            peer.expect(400, "GET", "/api/matches/explain/" + id, null);
            student.expect(409, "POST", "/api/requests/" + peerId, ROOMMATE);
            peer.expect(409, "POST", "/api/requests/" + id, ROOMMATE);

            friend.expect(200, "PUT", AVAILABILITY, PAUSED);
            long social = request(student, friendId, Map.of("purpose", "SOCIAL"));
            assertFalse(friend.get("/api/requests/incoming").get(0).get("roommateAcceptancePaused").asBoolean());
            friend.expect(200, "POST", "/api/requests/" + social + "/accept", null);
            long socialRoom = friend.get("/api/chat/rooms").get(0).get("roomId").asLong();
            student.send(socialRoom, "Social chat still works");
            assertEquals("Social chat still works", friend.get("/api/chat/rooms/" + socialRoom + "/messages").get("items").get(0).get("content").asString());

            fresh.expect(200, "PUT", AVAILABILITY, SEEKING);
            long pending = request(student, peerId, ROOMMATE);
            student.expect(200, "PUT", AVAILABILITY, PAUSED);
            assertTrue(peer.get("/api/requests/incoming").get(0).get("roommateAcceptancePaused").asBoolean());
            assertEquals(pending, student.get("/api/requests/outgoing").get(0).get("id").asLong());
            peer.expect(409, "POST", "/api/requests/" + pending + "/accept", null);
            peer.expect(200, "POST", "/api/requests/" + pending + "/reject", null);
            student.expect(200, "PUT", AVAILABILITY, SEEKING);
            assertEquals(pending, request(student, peerId, ROOMMATE));
            peer.expect(200, "PUT", AVAILABILITY, PAUSED);
            peer.expect(409, "POST", "/api/requests/" + pending + "/accept", null);
            student.expect(200, "DELETE", "/api/requests/" + pending, null);
            peer.expect(200, "PUT", AVAILABILITY, SEEKING);
            assertEquals(pending, request(student, peerId, ROOMMATE));
            assertFalse(peer.get("/api/requests/incoming").get(0).get("roommateAcceptancePaused").asBoolean());
            peer.expect(200, "POST", "/api/requests/" + pending + "/accept", null);
            peer.expect(200, "PUT", AVAILABILITY, PAUSED);
            assertEquals(pending, request(student, peerId, ROOMMATE));
            assertEquals(1, peer.get("/api/friends").size());
            assertEquals(1, peer.get("/api/chat/rooms").size());
            assertEquals(1, count("SELECT COUNT(*) FROM match_requests WHERE from_user_id=? AND to_user_id=? AND status='ACCEPTED'", id, peerId));
        }
    }

    @Test
    void availabilityValidatesOwnershipAndSessionAndDoesNotInvalidateAnEmailChangeGrant() throws Exception {
        String address = email();
        long id = seed(address, true);
        try (var student = new Browser(); var staff = new Browser(); var anonymous = new Browser(); var second = new Browser()) {
            student.login(address, PASSWORD);
            second.login(address, PASSWORD);
            staff.login(STAFF, PASSWORD);
            anonymous.expect(401, "GET", AVAILABILITY, null);
            anonymous.expect(401, "PUT", AVAILABILITY, PAUSED);
            staff.expect(403, "PUT", AVAILABILITY, PAUSED);
            assertEquals(403, student.call("PUT", AVAILABILITY, PAUSED, false).statusCode());
            for (Object invalid : List.of(Map.of(), Map.of("state", "paused"), Map.of("state", true),
                    Map.of("state", "DELETED"), Map.of("state", "PAUSED", "accountId", STAFF_ID))) {
                student.expect(400, "PUT", AVAILABILITY, invalid);
            }
            assertEquals("SEEKING", student.get(AVAILABILITY).get("state").asString());
            var links = captureChangeLinks();
            String destination = email();
            student.expect(202, "POST", EMAIL_CHANGE + "/request", changeRequest(destination));
            String token = takeChangeToken(links, destination);
            second.expect(200, "PUT", AVAILABILITY, PAUSED);
            student.expect(204, "POST", EMAIL_CHANGE + "/confirm", confirmChange(token, PASSWORD));
            second.expect(401, "PUT", AVAILABILITY, SEEKING);
            student.login(destination, PASSWORD);
            assertEquals("PAUSED", student.get(AVAILABILITY).get("state").asString());
            jdbc.update("UPDATE users SET status='TEMP_BLOCKED' WHERE id=?", id);
            student.expect(403, "PUT", AVAILABILITY, SEEKING);
            assertEquals(0, count("SELECT roommate_seeking+0 FROM users WHERE id=?", id));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentPauseAndRoommateRequestAreSerialized(boolean accepting) throws Exception {
        String campus = UUID.randomUUID().toString();
        String first = email();
        String second = email();
        long firstId = seedRoommate(first, campus, "MALE");
        long secondId = seedRoommate(second, campus, "MALE");
        try (var sender = new Browser(); var peer = new Browser(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            sender.login(first, PASSWORD);
            peer.login(second, PASSWORD);
            long id = accepting ? request(sender, secondId, ROOMMATE) : 0;
            var go = new CountDownLatch(1);
            var change = workers.submit(() -> { go.await(); return sender.call("PUT", AVAILABILITY, PAUSED, true); });
            var operation = workers.submit(() -> {
                go.await();
                return accepting ? peer.call("POST", "/api/requests/" + id + "/accept", null, true)
                        : peer.call("POST", "/api/requests/" + firstId, ROOMMATE, true);
            });
            go.countDown();
            assertEquals(200, change.get(5, TimeUnit.SECONDS).statusCode());
            int status = operation.get(5, TimeUnit.SECONDS).statusCode();
            assertTrue(status == 200 || status == 409);
            if (accepting) {
                assertEquals(status == 200 ? "ACCEPTED" : "PENDING",
                        jdbc.queryForObject("SELECT status FROM match_requests WHERE id=?", String.class, id));
                assertEquals(status == 200 ? 1 : 0, peer.get("/api/chat/rooms").size());
                if (status == 409) peer.expect(409, "POST", "/api/requests/" + id + "/accept", null);
            } else {
                assertEquals(status == 200 ? 1 : 0,
                        count("SELECT COUNT(*) FROM match_requests WHERE from_user_id=? AND to_user_id=?", secondId, firstId));
                if (status == 200) {
                    long pending = sender.get("/api/requests/incoming").get(0).get("id").asLong();
                    sender.expect(409, "POST", "/api/requests/" + pending + "/accept", null);
                }
            }
            assertEquals("PAUSED", sender.get(AVAILABILITY).get("state").asString());
        }
    }

    @Test
    void concurrentAvailabilityWritesAndClosureLeaveOnlyAValidTerminalState() throws Exception {
        String address = email();
        long id = seed(address, true);
        try (var student = new Browser(); var second = new Browser(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            student.login(address, PASSWORD);
            second.login(address, PASSWORD);
            long version = credentialVersion(id);
            long rowVersion = count("SELECT account_row_version FROM users WHERE id=?", id);
            var go = new CountDownLatch(1);
            var pause = workers.submit(() -> { go.await(); return student.call("PUT", AVAILABILITY, PAUSED, true); });
            var resume = workers.submit(() -> { go.await(); return second.call("PUT", AVAILABILITY, SEEKING, true); });
            go.countDown();
            assertEquals(200, pause.get(5, TimeUnit.SECONDS).statusCode());
            assertEquals(200, resume.get(5, TimeUnit.SECONDS).statusCode());
            boolean seeking = student.get(AVAILABILITY).get("state").asString().equals("SEEKING");
            assertEquals(rowVersion + (seeking ? 2 : 1), count("SELECT account_row_version FROM users WHERE id=?", id));
            assertEquals(version, credentialVersion(id));
            var update = new TransactionTemplate(transactionManager).execute(status -> {
                jdbc.queryForObject("SELECT closure_epoch FROM auth_mail_admission WHERE id=1 FOR UPDATE", Long.class);
                jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, id);
                var pending = workers.submit(() -> second.call("PUT", AVAILABILITY, SEEKING, true).statusCode());
                assertThrows(java.util.concurrent.TimeoutException.class, () -> pending.get(150, TimeUnit.MILLISECONDS));
                accountClosure.local(TestAccountSessions.local(id, address, version), "synthetic-availability", PASSWORD, "DELETE");
                return pending;
            });
            assertEquals(401, update.get(5, TimeUnit.SECONDS));
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND status='DELETED' AND roommate_seeking=0", id));
            student.expect(401, "GET", AVAILABILITY, null);
        }
    }

    @Test
    void concurrentAvailabilitySafetyAndRestrictionKeepBothBoundaries() throws Exception {
        String campus = UUID.randomUUID().toString();
        String address = email();
        String peerAddress = email();
        long id = seedRoommate(address, campus, "MALE");
        long peerId = seedRoommate(peerAddress, campus, "MALE");
        try (var student = new Browser(); var peer = new Browser(); var staff = new Browser();
             var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            student.login(address, PASSWORD);
            peer.login(peerAddress, PASSWORD);
            staff.login(STAFF, PASSWORD);
            var start = new CountDownLatch(1);
            var pause = workers.submit(() -> { start.await(); return student.call("PUT", AVAILABILITY, PAUSED, true).statusCode(); });
            var block = workers.submit(() -> { start.await(); return peer.call("POST", "/api/safety/block/" + id, null, true).statusCode(); });
            start.countDown();
            assertEquals(200, pause.get(5, TimeUnit.SECONDS));
            assertEquals(200, block.get(5, TimeUnit.SECONDS));
            peer.expect(400, "POST", "/api/requests/" + id, Map.of("purpose", "SOCIAL"));
            peer.expect(200, "DELETE", "/api/safety/block/" + id, null);
            assertEquals(0, peer.get("/api/matches/feed").get("total").asInt());
            student.expect(409, "POST", "/api/requests/" + peerId, ROOMMATE);

            var race = new CountDownLatch(1);
            var resume = workers.submit(() -> { race.await(); return student.call("PUT", AVAILABILITY, SEEKING, true).statusCode(); });
            var restrict = workers.submit(() -> {
                race.await();
                return staff.call("PATCH", "/api/admin/users/" + id + "/status", Map.of("status", "TEMP_BLOCKED"), true).statusCode();
            });
            race.countDown();
            assertEquals(200, restrict.get(5, TimeUnit.SECONDS));
            int status = resume.get(5, TimeUnit.SECONDS);
            assertTrue(status == 200 || status == 401 || status == 403);
            assertEquals(status == 200 ? 1 : 0, count("SELECT roommate_seeking+0 FROM users WHERE id=?", id));
            assertEquals("TEMP_BLOCKED", jdbc.queryForObject("SELECT status FROM users WHERE id=?", String.class, id));
            assertEquals(0, peer.get("/api/matches/feed").get("total").asInt());
        }
    }

    private long seedRoommate(String address, String campus, String gender) {
        long id = seed(address, true);
        jdbc.update("INSERT INTO profiles(user_id,campus,degree,year_of_study,gender,gender_preference) VALUES (?,?,'Computing',2,?,?)",
                id, campus, gender, gender);
        jdbc.update("INSERT INTO preferences(user_id,sleep_schedule,cleanliness,noise_tolerance) VALUES (?,3,3,3)", id);
        return id;
    }

    private long request(Browser browser, long recipient, Map<String, String> payload) throws Exception {
        return JSON.readTree(browser.expect(200, "POST", "/api/requests/" + recipient, payload).body()).get("id").asLong();
    }

    @Test
    void localClosurePurgesAccountAndArchivesOnlyAuthorizedChatHistory() throws Exception {
        try (var former = new Browser(); var peer = new Browser(); var otherTab = new Browser();
             var outsider = new Browser(); var previouslyBlocked = new Browser()) {
            long room = loginPair(former, peer);
            long id = former.get("/api/me").get("id").asLong();
            long peerId = peer.get("/api/me").get("id").asLong();
            String address = former.email;
            otherTab.login(address, PASSWORD);
            String thirdEmail = email();
            seed(thirdEmail, true);
            outsider.login(thirdEmail, PASSWORD);
            String blockedEmail = email();
            long blockedId = seed(blockedEmail, true);
            previouslyBlocked.login(blockedEmail, PASSWORD);
            jdbc.update("INSERT INTO chat_rooms () VALUES ()");
            long blockedRoom = count("SELECT MAX(id) FROM chat_rooms");
            jdbc.update("INSERT INTO chat_members (room_id,user_id) VALUES (?,?),(?,?)", blockedRoom, id, blockedRoom, blockedId);
            jdbc.update("INSERT INTO blocks (blocker_user_id,blocked_user_id) VALUES (?,?)", blockedId, id);
            jdbc.update("INSERT INTO preferences (user_id,sleep_schedule) VALUES (?,3)", id);
            jdbc.update("INSERT INTO match_requests (from_user_id,to_user_id,status,purpose) VALUES (?,?,'ACCEPTED','SOCIAL')", id, peerId);
            jdbc.update("INSERT INTO match_requests (from_user_id,to_user_id,status,purpose) VALUES (?,?,'PENDING','SOCIAL')", id, blockedId);
            jdbc.update("INSERT INTO reports (reporter_user_id,reported_user_id,reason) VALUES (?,?,'Synthetic report')", peerId, id);
            jdbc.update("INSERT INTO moderation_cases (reported_user_id,status) VALUES (?,'OPEN')", id);
            var portrait = former.upload(UploadTestSupport.image("png"));
            assertEquals(200, portrait.statusCode());
            String picture = JSON.readTree(portrait.body()).get("url").asString();
            Path image = Path.of(appProps.getUploadsDir()).resolve(picture.substring("/uploads/".length()));
            Path failingPath = image.getParent().resolve("profile-9999.png");
            Files.createDirectory(failingPath);
            String recovery = seedRecoveryGrant(id);
            var links = captureChangeLinks();
            String alternate = email();
            former.expect(202, "POST", EMAIL_CHANGE + "/request", changeRequest(alternate));
            String emailChange = takeChangeToken(links, alternate);
            var payload = deletion(PASSWORD);
            assertEquals(403, former.call("POST", DELETE_ACCOUNT, payload, false).statusCode());
            try (var anonymous = new Browser(); var staff = new Browser()) {
                anonymous.expect(401, "POST", DELETE_ACCOUNT, payload);
                staff.login(STAFF, PASSWORD);
                staff.expect(403, "POST", DELETE_ACCOUNT, payload);
            }
            former.expect(400, "POST", DELETE_ACCOUNT, Map.of("currentPassword", PASSWORD));
            former.expect(422, "POST", DELETE_ACCOUNT, deletion("wrong-password"));
            former.send(room, "Shared history");
            var attachmentPath = "chat/" + room + "/u" + id + "-1234.png";
            Path attachment = Path.of(appProps.getUploadsDir()).resolve(attachmentPath);
            Files.createDirectories(attachment.getParent());
            Files.write(attachment, UploadTestSupport.image("png"));
            jdbc.update("""
                    INSERT INTO messages(room_id,sender_user_id,type,attachment_url,created_at)
                    SELECT ?,?,'IMAGE',?,DATE_ADD(MAX(created_at), INTERVAL 1 SECOND) FROM messages WHERE room_id=?
                    """, room, id, "/uploads/" + attachmentPath, room);
            peer.expect(200, "GET", "/uploads/" + attachmentPath, null);
            String streamPath = transportPath();
            try (var socket = connectRaw(otherTab); var peerSocket = connectRaw(peer); var stream = openStreaming(otherTab, streamPath, room);
                 var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                socket.send(subscribeFrame(room));
                peerSocket.send(subscribeFrame(room));
                waitFor(() -> brokerSubscriptions(room) == 3);
                var eof = executor.submit(stream::readAllBytes);
                long version = credentialVersion(id);
                former.expect(204, "POST", DELETE_ACCOUNT, payload);
                waitFor(() -> brokerSubscriptions(room) == 0);
                socket.closed.handle((code, failure) -> null).get(3, TimeUnit.SECONDS);
                peerSocket.closed.handle((code, failure) -> null).get(3, TimeUnit.SECONDS);
                eof.get(3, TimeUnit.SECONDS);
                assertEquals(version + 1, credentialVersion(id));
            }
            former.expect(401, "GET", "/api/me", null);
            otherTab.expect(401, "GET", "/api/my/prefs", null);
            otherTab.expect(401, "POST", DELETE_ACCOUNT, payload);
            peer.expect(404, "GET", picture, null);
            peer.expect(404, "GET", "/api/users/" + id, null);
            peer.expect(403, "POST", "/api/chat/rooms/" + room + "/messages", Map.of("content", "new"));
            peer.expect(403, "GET", "/uploads/" + attachmentPath, null);
            outsider.expect(403, "GET", "/api/chat/rooms/" + room + "/messages", null);
            previouslyBlocked.expect(403, "GET", "/api/chat/rooms/" + blockedRoom + "/messages", null);
            assertTrue(peer.get("/api/chat/rooms").get(0).get("archived").asBoolean());
            assertTrue(peer.get("/api/chat/rooms").get(0).get("otherUserId").isNull());
            var history = peer.get("/api/chat/rooms/" + room + "/messages").get("items");
            assertEquals("Deleted account", history.get(0).get("senderName").asString());
            assertTrue(history.get(0).get("senderUserId").isNull());
            String alias = history.get(0).get("attachmentUrl").asString();
            assertTrue(alias.startsWith("/uploads/chat-history/" + room + "/"));
            peer.expect(200, "GET", alias, null);
            peer.expect(200, "PUT", AVAILABILITY, PAUSED);
            peer.expect(200, "GET", "/api/chat/rooms/" + room + "/messages", null);
            peer.expect(200, "GET", alias, null);
            outsider.expect(403, "GET", alias, null);
            assertEquals("Shared history", history.get(1).get("content").asString());
            assertTrue(Files.exists(attachment));
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND status='DELETED' AND email IS NULL AND password_hash IS NULL", id));
            assertEquals(0, count("SELECT COUNT(*) FROM profiles WHERE user_id=?", id));
            assertEquals(0, count("SELECT COUNT(*) FROM preferences WHERE user_id=?", id));
            assertEquals(0, count("SELECT COUNT(*) FROM match_requests WHERE from_user_id=? OR to_user_id=?", id, id));
            assertEquals(1, count("SELECT COUNT(*) FROM reports WHERE reported_user_id=?", id));
            assertEquals(1, count("SELECT COUNT(*) FROM moderation_cases WHERE reported_user_id=?", id));
            assertEquals(0, count("SELECT COUNT(*) FROM auth_email_change_intent WHERE account_id=?", id));
            assertThrows(org.springframework.dao.DataAccessException.class,
                    () -> jdbc.update("UPDATE users SET status='ACTIVE',deleted_at=NULL,email=?,created_at=UTC_TIMESTAMP(),auth_provider='LOCAL' WHERE id=?", address, id));
            Object cleaner = applicationContext.getBean("closedAccountMediaCleanup");
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(cleaner, "sweep");
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND profile_cleanup_after IS NOT NULL", id));
            Files.delete(failingPath);
            jdbc.update("UPDATE users SET profile_cleanup_after=UTC_TIMESTAMP(3) WHERE id=?", id);
            org.springframework.test.util.ReflectionTestUtils.invokeMethod(cleaner, "sweep");
            assertFalse(Files.exists(image));
            assertEquals(0, count("SELECT COUNT(*) FROM users WHERE id=? AND profile_cleanup_after IS NOT NULL", id));
            former.expect(400, "POST", "/api/auth/reset", Map.of("token", recovery, "newPassword", REPLACEMENT));
            former.expect(401, "POST", "/api/auth/login", Map.of("email", address, "password", PASSWORD));
            recordMail();
            former.expect(202, "POST", "/api/auth/signup", Map.of("email", address));
            former.expect(204, "POST", "/api/auth/verification/confirm",
                    Map.of("token", nextToken(address), "name", "New student", "password", PASSWORD));
            former.login(address, PASSWORD);
            assertNotEquals(id, former.get("/api/me").get("id").asLong());
            former.expect(400, "POST", EMAIL_CHANGE + "/confirm", confirmChange(emailChange, PASSWORD));
            assertTrue(former.get("/api/chat/rooms").isEmpty());
        }
    }

    @Test
    void authorizedModerationHoldSurvivesClosureAndRequiresExplicitRelease() throws Exception {
        String address = email();
        long id = seed(address, true);
        try (var former = new Browser(); var staff = new Browser(); var enrolling = new Browser(); var alternate = new Browser()) {
            jdbc.update("INSERT INTO moderation_cases (reported_user_id,status) VALUES (?,'OPEN')", id);
            long caseId = count("SELECT id FROM moderation_cases WHERE reported_user_id=?", id);
            String hold = "/api/admin/cases/" + caseId + "/reenrollment-hold";
            former.login(address, PASSWORD);
            staff.login(STAFF, PASSWORD);
            former.expect(403, "POST", hold, Map.of("reason", "Synthetic justification"));
            staff.expect(400, "POST", hold, Map.of("reason", " "));
            staff.expect(204, "POST", hold, Map.of("reason", "Synthetic moderation decision"));
            assertEquals(1, count("SELECT COUNT(*) FROM auth_reenrollment_hold WHERE case_id=? AND created_by=? AND key_version=1", caseId, STAFF_ID));
            former.expect(409, "POST", EMAIL_CHANGE + "/request", changeRequest(email()));
            former.expect(204, "POST", DELETE_ACCOUNT, deletion(PASSWORD));
            recordMail();
            enrolling.expect(202, "POST", "/api/auth/signup", Map.of("email", address));
            assertNull(MAIL.poll(400, TimeUnit.MILLISECONDS));
            String otherEmail = email();
            seed(otherEmail, true);
            alternate.login(otherEmail, PASSWORD);
            alternate.expect(409, "POST", EMAIL_CHANGE + "/request", changeRequest(address));
            alternate.expect(403, "POST", hold + "/release", Map.of("reason", "Synthetic release"));
            staff.expect(204, "POST", hold + "/release", Map.of("reason", "Synthetic approved release"));
            assertEquals(1, count("SELECT COUNT(*) FROM auth_reenrollment_hold WHERE case_id=? AND released_by=?", caseId, STAFF_ID));
            enrolling.expect(202, "POST", "/api/auth/signup", Map.of("email", address));
            enrolling.expect(204, "POST", "/api/auth/verification/confirm",
                    Map.of("token", nextToken(address), "name", "New student", "password", PASSWORD));
        }
    }

    @Test
    void simultaneousClosureRequestsCanCommitOnlyOnce() throws Exception {
        String address = email();
        long id = seed(address, true);
        try (var first = new Browser(); var second = new Browser(); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            first.login(address, PASSWORD);
            second.login(address, PASSWORD);
            long version = credentialVersion(id);
            var start = new CountDownLatch(1);
            var one = executor.submit(() -> { start.await(); return first.call("POST", DELETE_ACCOUNT, deletion(PASSWORD), true).statusCode(); });
            var two = executor.submit(() -> { start.await(); return second.call("POST", DELETE_ACCOUNT, deletion(PASSWORD), true).statusCode(); });
            start.countDown();
            assertEquals(java.util.Set.of(204, 401), java.util.Set.of(one.get(5, TimeUnit.SECONDS), two.get(5, TimeUnit.SECONDS)));
            assertEquals(version + 1, credentialVersion(id));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"password", "recovery", "email", "sign-out"})
    void concurrentIdentityMutationAndClosureCannotBothCommit(String competing) throws Exception {
        String address = email();
        long id = seed(address, true);
        try (var closing = new Browser(); var other = new Browser(); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            closing.login(address, PASSWORD);
            if (!competing.equals("recovery")) other.login(address, PASSWORD);
            long before = credentialVersion(id);
            String path;
            Object body;
            switch (competing) {
                case "password" -> {
                    path = "/api/auth/change-password";
                    body = passwordChange(PASSWORD, REPLACEMENT, REPLACEMENT);
                }
                case "recovery" -> {
                    path = "/api/auth/reset";
                    body = Map.of("token", seedRecoveryGrant(id), "newPassword", REPLACEMENT);
                }
                case "email" -> {
                    var links = captureChangeLinks();
                    String destination = email();
                    other.expect(202, "POST", EMAIL_CHANGE + "/request", changeRequest(destination));
                    path = EMAIL_CHANGE + "/confirm";
                    body = confirmChange(takeChangeToken(links, destination), PASSWORD);
                }
                default -> {
                    path = "/api/auth/logout-all";
                    body = null;
                }
            }
            var start = new CountDownLatch(1);
            var deletion = executor.submit(() -> { start.await(); return closing.call("POST", DELETE_ACCOUNT, deletion(PASSWORD), true).statusCode(); });
            var mutation = executor.submit(() -> { start.await(); return other.call("POST", path, body, true).statusCode(); });
            start.countDown();
            int closeStatus = deletion.get(5, TimeUnit.SECONDS);
            int mutateStatus = mutation.get(5, TimeUnit.SECONDS);
            if (closeStatus == 204) {
                assertEquals(competing.equals("recovery") ? 400 : 401, mutateStatus);
                assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND status='DELETED'", id));
            } else {
                assertEquals(401, closeStatus);
                assertEquals(204, mutateStatus);
                assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND status='ACTIVE'", id));
            }
            assertEquals(before + 1, credentialVersion(id));
        }
    }

    @Test
    void failedClosureRollsBackArchiveAndDependentData() throws Exception {
        try (var former = new Browser(); var peer = new Browser()) {
            long room = loginPair(former, peer);
            long id = former.get("/api/me").get("id").asLong();
            long version = credentialVersion(id);
            jdbc.update("INSERT INTO preferences (user_id,sleep_schedule) VALUES (?,3)", id);
            former.send(room, "The prior message survives rollback");
            var portrait = former.upload(UploadTestSupport.image("png"));
            assertEquals(200, portrait.statusCode());
            String picture = JSON.readTree(portrait.body()).get("url").asString();
            String recovery = seedRecoveryGrant(id);
            jdbc.execute("""
                    CREATE TRIGGER synthetic_closure_fail BEFORE UPDATE ON users FOR EACH ROW BEGIN
                        IF OLD.id=%d AND NEW.status='DELETED' THEN
                            SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Synthetic rollback probe';
                        END IF;
                    END
                    """.formatted(id));
            try {
                former.expect(500, "POST", DELETE_ACCOUNT, deletion(PASSWORD));
            } finally {
                jdbc.execute("DROP TRIGGER synthetic_closure_fail");
            }
            assertEquals(version, credentialVersion(id));
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND status='ACTIVE' AND reset_token_digest=SHA2(?,256)", id, recovery));
            assertEquals(1, count("SELECT COUNT(*) FROM chat_rooms WHERE id=? AND archived_at IS NULL", room));
            former.expect(200, "GET", picture, null);
            assertEquals(3, former.get("/api/my/prefs").get("sleepSchedule").asInt());
            peer.send(room, "The room still accepts messages after rollback");
        }
    }

    @Test
    void closureFencesQueuedEnrollmentBeforeItCanMintANewGrant() throws Exception {
        String address = email();
        long id = seed(address, true);
        recordMail();
        var mailExecutor = applicationContext.getBean("verificationExecutor", java.util.concurrent.ThreadPoolExecutor.class);
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        mailExecutor.execute(() -> {
            held.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        try (var closing = new Browser(); var signup = new Browser()) {
            assertTrue(held.await(3, TimeUnit.SECONDS));
            closing.login(address, PASSWORD);
            signup.expect(202, "POST", "/api/auth/signup", Map.of("email", address));
            assertEquals(1, mailExecutor.getQueue().size());
            closing.expect(204, "POST", DELETE_ACCOUNT, deletion(PASSWORD));
            release.countDown();
            waitFor(() -> mailExecutor.getQueue().isEmpty() && mailExecutor.getActiveCount() == 0);
            assertNull(MAIL.poll());
            assertEquals(0, count("SELECT COUNT(*) FROM auth_verification_family WHERE email=?", address));
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND status='DELETED'", id));
        } finally {
            release.countDown();
        }
    }

    @Test
    void closureRejectsStaleUploadConnectionAndLocalAuthenticationWriters() throws Exception {
        try (var former = new Browser(); var peer = new Browser(); var anonymous = new Browser();
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            String address = email();
            String peerAddress = email();
            long id = seed(address, true);
            long peerId = seed(peerAddress, true);
            former.login(address, PASSWORD);
            peer.login(peerAddress, PASSWORD);
            long version = credentialVersion(id);
            var replies = new TransactionTemplate(transactionManager).execute(status -> {
                jdbc.queryForObject("SELECT closure_epoch FROM auth_mail_admission WHERE id=1 FOR UPDATE", Long.class);
                jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, id);
                var picture = executor.submit(() -> former.upload(UploadTestSupport.image("png")).statusCode());
                var relationship = executor.submit(() -> peer.call("POST", "/api/requests/" + id, Map.of("purpose", "SOCIAL"), true).statusCode());
                var login = executor.submit(() -> anonymous.call("POST", "/api/auth/login", Map.of("email", address, "password", PASSWORD), true).statusCode());
                assertThrows(java.util.concurrent.TimeoutException.class, () -> picture.get(140, TimeUnit.MILLISECONDS));
                assertThrows(java.util.concurrent.TimeoutException.class, () -> relationship.get(140, TimeUnit.MILLISECONDS));
                assertThrows(java.util.concurrent.TimeoutException.class, () -> login.get(140, TimeUnit.MILLISECONDS));
                accountClosure.local(TestAccountSessions.local(id, address, version), "synthetic-closure", PASSWORD, "DELETE");
                return List.of(picture, relationship, login);
            });
            assertEquals(401, replies.get(0).get(5, TimeUnit.SECONDS));
            assertTrue(java.util.Set.of(400, 403, 404).contains(replies.get(1).get(5, TimeUnit.SECONDS)));
            assertEquals(401, replies.get(2).get(5, TimeUnit.SECONDS));
            assertEquals(0, count("SELECT COUNT(*) FROM profiles WHERE user_id=?", id));
            assertEquals(0, count("SELECT COUNT(*) FROM match_requests WHERE from_user_id=? AND to_user_id=?", peerId, id));
            anonymous.expect(401, "GET", "/api/me", null);
        }
    }

    private static Map<String, String> deletion(String password) {
        return Map.of("currentPassword", password, "acknowledgement", "DELETE");
    }

    @Test
    void emailChangeUsesFreshPasswordAndRevokesRealTransportsMediaAndRecovery() throws Exception {
        var links = captureChangeLinks();
        var notices = new LinkedBlockingQueue<String>();
        doAnswer(call -> {
            String old = call.getArgument(0);
            assertEquals(0, count("SELECT COUNT(*) FROM users WHERE sign_in_email=?", old));
            notices.add(old);
            return null;
        }).when(verificationMailer).sendEmailChangeNotice(anyString());

        try (var peer = new Browser(); var first = new Browser(); var second = new Browser(); var anonymous = new Browser()) {
            long room = loginPair(peer, first);
            String old = first.email;
            String destination = email();
            long id = first.get("/api/me").get("id").asLong();
            long version = credentialVersion(id);
            String recovery = seedRecoveryGrant(id);
            String storedHash = jdbc.queryForObject("SELECT password_hash FROM users WHERE id=?", String.class, id);
            jdbc.update("INSERT INTO preferences (user_id,sleep_schedule) VALUES (?,3)", id);
            var photo = first.upload(UploadTestSupport.image("png"));
            assertEquals(200, photo.statusCode());
            String media = JSON.readTree(photo.body()).get("url").asString();
            first.expect(202, "POST", EMAIL_CHANGE + "/request", changeRequest(" " + destination.toUpperCase(java.util.Locale.ROOT) + " "));
            var token = takeChangeToken(links, destination);
            assertEquals(version, credentialVersion(id));
            assertEquals(old, first.get(EMAIL_CHANGE).get("currentEmail").asString());
            assertEquals(destination, first.get(EMAIL_CHANGE).get("pending").get("newEmail").asString());
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND reset_token_digest=SHA2(?,256)", id, recovery));
            anonymous.expect(401, "POST", EMAIL_CHANGE + "/confirm", confirmChange(token, PASSWORD));
            assertEquals(403, first.call("POST", EMAIL_CHANGE + "/confirm", confirmChange(token, PASSWORD), false).statusCode());
            first.expect(405, "GET", EMAIL_CHANGE + "/confirm", null);
            first.expect(422, "POST", EMAIL_CHANGE + "/confirm", Map.of("token", token));
            first.expect(422, "POST", EMAIL_CHANGE + "/confirm", confirmChange(token, "incorrect-password"));
            assertEquals(version, credentialVersion(id));

            // A later independent login advances the optimistic row version without changing identity.
            long issuedVersion = count("SELECT issued_account_row_version FROM auth_email_change_intent WHERE account_id=?", id);
            second.login(old, PASSWORD);
            assertTrue(count("SELECT account_row_version FROM users WHERE id=?", id) > issuedVersion);
            second.expect(200, "GET", media, null);
            String path = transportPath();
            try (var nativeSocket = connectRaw(second); var stream = openStreaming(second, path, room);
                 var worker = Executors.newVirtualThreadPerTaskExecutor()) {
                nativeSocket.send(subscribeFrame(room));
                waitFor(() -> brokerSubscriptions(room) == 2);
                peer.send(room, "before email change");
                assertEquals("before email change", nativeSocket.message().get("content").asString());
                readUntil(stream, "before email change");
                var eof = worker.submit(stream::readAllBytes);
                first.expect(204, "POST", EMAIL_CHANGE + "/confirm", confirmChange(token, PASSWORD));
                waitFor(() -> brokerSubscriptions(room) == 0);
                nativeSocket.closed.handle((code, error) -> null).get(3, TimeUnit.SECONDS);
                assertTrue(nativeSocket.socket.isInputClosed());
                eof.get(3, TimeUnit.SECONDS);
                second.expect(401, "GET", media, null);
                second.expect(401, "GET", "/api/my/prefs", null);
                second.expect(401, "POST", path + "/xhr_send", List.of(connectFrame()));
                first.expect(401, "GET", "/api/me", null);
            }
            assertEquals(old, notices.poll(5, TimeUnit.SECONDS));
            assertEquals(version + 1, credentialVersion(id));
            assertEquals(storedHash, jdbc.queryForObject("SELECT password_hash FROM users WHERE id=?", String.class, id));
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND sign_in_email=? AND verified_email=? AND reset_token_digest IS NULL",
                    id, destination, destination));
            anonymous.expect(400, "POST", "/api/auth/reset", Map.of("token", recovery, "newPassword", REPLACEMENT));
            first.expect(401, "POST", "/api/auth/login", Map.of("email", old, "password", PASSWORD));
            first.login(destination, PASSWORD);
            assertEquals(id, first.get("/api/me").get("id").asLong());
            assertEquals(3, first.get("/api/my/prefs").get("sleepSchedule").asInt());
            first.expect(200, "GET", media, null);
            first.expect(400, "POST", EMAIL_CHANGE + "/confirm", confirmChange(token, PASSWORD));
            assertEquals(1, count("SELECT COUNT(*) FROM messages WHERE room_id=?", room));
            assertEquals(2, count("SELECT COUNT(*) FROM chat_members WHERE room_id=?", room));
        }
    }

    @Test
    void emailChangeResendReplacesGrantAndCancellationKeepsCooldown() throws Exception {
        var links = captureChangeLinks();
        String old = email();
        long id = seed(old, true);
        String destination = email();
        String taken = email();
        seed(taken, true);
        try (var first = new Browser(); var other = new Browser()) {
            other.expect(401, "POST", EMAIL_CHANGE + "/request", changeRequest(destination));
            first.login(old, PASSWORD);
            assertEquals(403, first.call("POST", EMAIL_CHANGE + "/request", changeRequest(destination), false).statusCode());
            first.expect(400, "POST", EMAIL_CHANGE + "/request", changeRequest("not an email"));
            first.expect(400, "POST", EMAIL_CHANGE + "/request", changeRequest(" " + old + " "));
            first.expect(422, "POST", EMAIL_CHANGE + "/request", Map.of("newEmail", destination, "currentPassword", "wrong-password"));
            first.expect(409, "POST", EMAIL_CHANGE + "/request", changeRequest(taken));
            assertEquals(0, count("SELECT COUNT(*) FROM auth_email_change_intent WHERE account_id=?", id));
            first.expect(202, "POST", EMAIL_CHANGE + "/request", changeRequest(destination));
            String token = takeChangeToken(links, destination);
            first.expect(429, "POST", EMAIL_CHANGE + "/resend", Map.of("issuedAt", pendingRevision(first), "currentPassword", PASSWORD));
            String otherEmail = email();
            seed(otherEmail, true);
            other.login(otherEmail, PASSWORD);
            other.expect(400, "POST", EMAIL_CHANGE + "/confirm", confirmChange(token, PASSWORD));
            first.expect(400, "POST", EMAIL_CHANGE + "/confirm", confirmChange(token.substring(4), PASSWORD));
            jdbc.update("""
                    UPDATE auth_email_change_intent SET issued_at=issued_at-INTERVAL 61 SECOND,
                        expires_at=expires_at-INTERVAL 61 SECOND WHERE account_id=?
                    """, id);
            String previousRevision = pendingRevision(first);
            first.expect(202, "POST", EMAIL_CHANGE + "/resend", Map.of("issuedAt", previousRevision, "currentPassword", PASSWORD));
            String replacement = takeChangeToken(links, destination);
            assertNotEquals(token, replacement);
            first.expect(400, "POST", EMAIL_CHANGE + "/confirm", confirmChange(token, PASSWORD));
            first.expect(400, "POST", EMAIL_CHANGE + "/cancel", Map.of("issuedAt", previousRevision));
            first.expect(200, "POST", EMAIL_CHANGE + "/cancel", Map.of("issuedAt", pendingRevision(first)));
            first.expect(400, "POST", EMAIL_CHANGE + "/confirm", confirmChange(replacement, PASSWORD));
            assertEquals(1, count("SELECT COUNT(*) FROM auth_email_change_intent WHERE account_id=? AND cancelled_at IS NOT NULL", id));
            assertTrue(first.get(EMAIL_CHANGE).get("retryAt").isString());
            assertEquals(old, first.get("/api/me").get("email").asString());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"change-password", "reset", "logout-all", "restrict"})
    void emailChangeRejectsGrantsStaleAfterAccountSecurityMutation(String mutation) throws Exception {
        var links = captureChangeLinks();
        String old = email();
        long id = seed(old, true);
        String destination = email();
        try (var first = new Browser(); var other = new Browser()) {
            first.login(old, PASSWORD);
            first.expect(202, "POST", EMAIL_CHANGE + "/request", changeRequest(destination));
            String token = takeChangeToken(links, destination);
            switch (mutation) {
                case "change-password" -> first.expect(204, "POST", "/api/auth/change-password",
                        passwordChange(PASSWORD, REPLACEMENT, REPLACEMENT));
                case "reset" -> other.expect(204, "POST", "/api/auth/reset",
                        Map.of("token", seedRecoveryGrant(id), "newPassword", REPLACEMENT));
                case "logout-all" -> first.expect(204, "POST", "/api/auth/logout-all", null);
                case "restrict" -> {
                    jdbc.update("UPDATE users SET status='TEMP_BLOCKED' WHERE id=?", id);
                    first.expect(403, "POST", EMAIL_CHANGE + "/request", changeRequest(destination));
                    first.expect(403, "POST", EMAIL_CHANGE + "/confirm", confirmChange(token, PASSWORD));
                    jdbc.update("UPDATE users SET status='ACTIVE', credential_version=credential_version+2 WHERE id=?", id);
                }
                default -> fail("unexpected test case");
            }
            first.expect(401, "POST", EMAIL_CHANGE + "/confirm", confirmChange(token, PASSWORD));
            String correct = mutation.equals("change-password") || mutation.equals("reset") ? REPLACEMENT : PASSWORD;
            other.login(old, correct);
            assertTrue(other.get(EMAIL_CHANGE).get("pending").isNull());
            other.expect(400, "POST", EMAIL_CHANGE + "/confirm", confirmChange(token, correct));
            assertEquals(old, other.get("/api/me").get("email").asString());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void emailChangeConcurrentConfirmationHasOneWinner(boolean sameAccount) throws Exception {
        var links = captureChangeLinks();
        String old = email();
        String secondAddress = sameAccount ? old : email();
        long firstId = seed(old, true);
        long secondId = sameAccount ? firstId : seed(secondAddress, true);
        String destination = email();
        try (var first = new Browser(); var second = new Browser(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            first.login(old, PASSWORD);
            second.login(secondAddress, PASSWORD);
            long firstVersion = credentialVersion(firstId);
            long secondVersion = credentialVersion(secondId);
            first.expect(202, "POST", EMAIL_CHANGE + "/request", changeRequest(destination));
            String token = takeChangeToken(links, destination);
            if (!sameAccount) second.expect(202, "POST", EMAIL_CHANGE + "/request", changeRequest(destination));
            String secondToken = sameAccount ? token : takeChangeToken(links, destination);
            var start = new CountDownLatch(1);
            var one = workers.submit(() -> {
                assertTrue(start.await(3, TimeUnit.SECONDS));
                return first.call("POST", EMAIL_CHANGE + "/confirm", confirmChange(token, PASSWORD), true).statusCode();
            });
            var two = workers.submit(() -> {
                assertTrue(start.await(3, TimeUnit.SECONDS));
                return second.call("POST", EMAIL_CHANGE + "/confirm", confirmChange(secondToken, PASSWORD), true).statusCode();
            });
            start.countDown();
            int a = one.get(6, TimeUnit.SECONDS);
            int b = two.get(6, TimeUnit.SECONDS);
            assertEquals(204, Math.min(a, b));
            assertEquals(sameAccount ? 401 : 409, Math.max(a, b));
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE sign_in_email=?", destination));
            if (sameAccount) assertEquals(firstVersion + 1, credentialVersion(firstId));
            else {
                long losingId = a == 204 ? secondId : firstId;
                assertEquals(a == 204 ? secondVersion : firstVersion, credentialVersion(losingId));
                assertEquals(1, count("SELECT COUNT(*) FROM auth_email_change_intent WHERE account_id=? AND consumed_at IS NULL", losingId));
            }
        }
    }

    @Test
    void emailChangeExpiresAndExistingEnrollmentCanWinTheAddress() throws Exception {
        var links = captureChangeLinks();
        recordMail();
        String old = email();
        long id = seed(old, true);
        try (var first = new Browser(); var enrolling = new Browser()) {
            first.login(old, PASSWORD);
            String expired = email();
            first.expect(202, "POST", EMAIL_CHANGE + "/request", changeRequest(expired));
            String expiredToken = takeChangeToken(links, expired);
            jdbc.update("""
                    UPDATE auth_email_change_intent SET issued_at=UTC_TIMESTAMP(3)-INTERVAL 25 HOUR,
                        expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 HOUR WHERE account_id=?
                    """, id);
            first.expect(400, "POST", EMAIL_CHANGE + "/confirm", confirmChange(expiredToken, PASSWORD));
            Object store = applicationContext.getBean("emailChangeIntents");
            Integer removed = org.springframework.test.util.ReflectionTestUtils.invokeMethod(store, "pruneExpired");
            assertTrue(removed != null && removed >= 1);
            assertEquals(0, count("SELECT COUNT(*) FROM auth_email_change_intent WHERE account_id=?", id));
            String target = email();
            first.expect(202, "POST", EMAIL_CHANGE + "/request", changeRequest(target));
            String link = takeChangeToken(links, target);
            enrolling.expect(202, "POST", "/api/auth/signup", Map.of("email", target));
            String enrollmentToken = nextToken(target);
            enrolling.expect(400, "POST", "/api/auth/verification/confirm", Map.of("token", link, "name", "Synthetic", "password", PASSWORD));
            enrolling.expect(204, "POST", "/api/auth/verification/confirm", Map.of("token", enrollmentToken, "name", "Synthetic", "password", PASSWORD));
            first.expect(409, "POST", EMAIL_CHANGE + "/confirm", confirmChange(link, PASSWORD));
            assertEquals(old, first.get("/api/me").get("email").asString());
        }
    }

    @Test
    void emailChangeDestinationLimitAlsoAppliesAcrossDifferentAccounts() throws Exception {
        var links = captureChangeLinks();
        String target = email();
        for (int attempt = 1; attempt <= 5; attempt++) {
            String address = email();
            long id = seed(address, true);
            try (var browser = new Browser()) {
                browser.login(address, PASSWORD);
                browser.expect(attempt <= 4 ? 202 : 429, "POST", EMAIL_CHANGE + "/request", changeRequest(target));
                if (attempt <= 4) takeChangeToken(links, target);
                else assertEquals(0, count("SELECT COUNT(*) FROM auth_email_change_intent WHERE account_id=?", id));
            }
        }
    }

    @Test
    void emailChangeNotificationRetriesOnlyKnownNonsubmissionAndCannotRollBackTheChange() throws Exception {
        var links = captureChangeLinks();
        String old = email();
        long id = seed(old, true);
        String target = email();
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var finished = new CountDownLatch(1);
        doAnswer(call -> {
            if (attempts.incrementAndGet() == 1) throw new VerificationMailer.NeverSubmitted();
            finished.countDown();
            throw new IOException("Synthetic ambiguous SMTP result");
        }).when(verificationMailer).sendEmailChangeNotice(old);
        try (var browser = new Browser()) {
            browser.login(old, PASSWORD);
            browser.expect(202, "POST", EMAIL_CHANGE + "/request", changeRequest(target));
            browser.expect(204, "POST", EMAIL_CHANGE + "/confirm", confirmChange(takeChangeToken(links, target), PASSWORD));
            assertTrue(finished.await(5, TimeUnit.SECONDS));
            org.mockito.Mockito.verify(verificationMailer, org.mockito.Mockito.times(2)).sendEmailChangeNotice(old);
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND sign_in_email=? AND verified_email=?", id, target, target));
            browser.login(target, PASSWORD);
        }
    }

    private LinkedBlockingQueue<Mail> captureChangeLinks() throws Exception {
        var links = new LinkedBlockingQueue<Mail>();
        doAnswer(call -> {
            links.add(new Mail(call.getArgument(0), call.getArgument(1)));
            return null;
        }).when(verificationMailer).sendEmailChangeLink(anyString(), any());
        return links;
    }

    private static String takeChangeToken(LinkedBlockingQueue<Mail> links, String destination) throws Exception {
        var mail = links.poll(5, TimeUnit.SECONDS);
        assertNotNull(mail, "Expected a queued email-change delivery");
        assertEquals(destination, mail.email());
        assertEquals("/welcome/confirm-email-change", mail.link().getPath());
        assertEquals("https", mail.link().getScheme());
        assertNull(mail.link().getQuery());
        assertTrue(mail.link().getFragment().startsWith("token=ec1."));
        return mail.link().getFragment().substring("token=".length());
    }

    private static Map<String, String> changeRequest(String email) { return Map.of("newEmail", email, "currentPassword", PASSWORD); }

    private static Map<String, String> confirmChange(String token, String password) {
        return Map.of("token", token, "currentPassword", password);
    }

    private static String pendingRevision(Browser browser) throws Exception {
        return browser.get(EMAIL_CHANGE).get("pending").get("issuedAt").asString();
    }

    @Test
    void signedInPasswordChangeValidatesProofAndPolicyAndRevokesRecovery() throws Exception {
        String email = email();
        long id = seed(email, true);
        long version = credentialVersion(id);
        String previousHash = jdbc.queryForObject("SELECT password_hash FROM users WHERE id=?", String.class, id);
        String token = seedRecoveryGrant(id);
        String atLimit = "🙂".repeat(18);
        try (var first = new Browser(); var second = new Browser(); var signedOut = new Browser()) {
            var valid = passwordChange(PASSWORD, atLimit, atLimit);
            signedOut.expect(401, "POST", "/api/auth/change-password", valid);
            first.login(email, PASSWORD);
            second.login(email, PASSWORD);
            assertEquals("LOCAL", first.get("/api/me").get("accountSecurity").asString());
            assertEquals(403, first.call("POST", "/api/auth/change-password", valid, false).statusCode());
            first.expect(422, "POST", "/api/auth/change-password", passwordChange("Incorrect-1", atLimit, atLimit));
            first.expect(409, "POST", "/api/auth/change-password", passwordChange(PASSWORD, PASSWORD, PASSWORD));
            first.expect(400, "POST", "/api/auth/change-password", passwordChange(PASSWORD, atLimit, PASSWORD));
            for (String invalid : List.of("🙂".repeat(7), atLimit + "x", "        ")) {
                first.expect(400, "POST", "/api/auth/change-password", passwordChange(PASSWORD, invalid, invalid));
            }
            assertEquals(previousHash, jdbc.queryForObject("SELECT password_hash FROM users WHERE id=?", String.class, id));
            assertEquals(version, credentialVersion(id));
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND reset_token_digest=SHA2(?,256)", id, token));

            first.expect(204, "POST", "/api/auth/change-password", valid);
            assertEquals(version + 1, credentialVersion(id));
            second.expect(401, "POST", "/api/auth/change-password", valid);
            first.expect(401, "POST", "/api/auth/login", Map.of("email", email, "password", PASSWORD));
            first.login(email, atLimit);
            second.login(email, atLimit);
            assertEquals(id, first.get("/api/me").get("id").asLong());
            signedOut.expect(400, "POST", "/api/auth/reset", Map.of("token", token, "newPassword", REPLACEMENT));
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND reset_token_digest IS NULL AND reset_digest_expires_at IS NULL", id));
            String minimum = "ස".repeat(8);
            first.expect(204, "POST", "/api/auth/change-password", passwordChange(atLimit, minimum, minimum));
            first.login(email, minimum);
            assertEquals(id, first.get("/api/me").get("id").asLong());
            assertEquals(version + 2, credentialVersion(id));
        }
    }

    @Test
    void restrictedStudentsCannotChangePasswordOrRevokeSessions() throws Exception {
        String email = email();
        long id = seed(email, true);
        try (var browser = new Browser(); var anonymous = new Browser()) {
            anonymous.expect(401, "POST", "/api/auth/logout-all", null);
            browser.login(email, PASSWORD);
            jdbc.update("UPDATE users SET status='TEMP_BLOCKED' WHERE id=?", id);
            long version = credentialVersion(id);
            browser.expect(403, "POST", "/api/auth/change-password", passwordChange(PASSWORD, REPLACEMENT, REPLACEMENT));
            browser.expect(403, "POST", "/api/auth/logout-all", null);
            assertEquals(version, credentialVersion(id));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void revocationRetiresNativeAndSockJsTransportsAndProtectsMedia(boolean changePassword) throws Exception {
        try (var peer = new Browser(); var initiating = new Browser(); var other = new Browser()) {
            long room = loginPair(peer, initiating);
            long id = initiating.get("/api/me").get("id").asLong();
            long version = credentialVersion(id);
            other.login(initiating.email, PASSWORD);
            jdbc.update("INSERT INTO preferences (user_id,sleep_schedule) VALUES (?,2)", id);
            var photo = initiating.upload(UploadTestSupport.image("png"));
            assertEquals(200, photo.statusCode());
            String media = JSON.readTree(photo.body()).get("url").asString();
            other.expect(200, "GET", media, null);
            assertEquals(403, initiating.call("POST", "/api/auth/logout-all", null, false).statusCode());
            String path = transportPath();
            try (var nativeSocket = connectRaw(other); var stream = openStreaming(other, path, room);
                 var worker = Executors.newVirtualThreadPerTaskExecutor()) {
                nativeSocket.send(subscribeFrame(room));
                waitFor(() -> brokerSubscriptions(room) == 2);
                peer.send(room, "before account-wide revocation");
                assertEquals("before account-wide revocation", nativeSocket.message().get("content").asString());
                readUntil(stream, "before account-wide revocation");
                var eof = worker.submit(stream::readAllBytes);
                if (changePassword) {
                    initiating.expect(204, "POST", "/api/auth/change-password", passwordChange(PASSWORD, REPLACEMENT, REPLACEMENT));
                } else {
                    initiating.expect(204, "POST", "/api/auth/logout-all", null);
                }
                waitFor(() -> brokerSubscriptions(room) == 0);
                nativeSocket.closed.handle((code, error) -> null).get(3, TimeUnit.SECONDS);
                assertTrue(nativeSocket.socket.isInputClosed());
                eof.get(3, TimeUnit.SECONDS);
                peer.send(room, "after account-wide revocation");
                other.expect(401, "GET", media, null);
                other.expect(401, "GET", "/api/my/prefs", null);
                other.expect(401, "POST", path + "/xhr_send", List.of(connectFrame()));
                initiating.expect(401, "GET", "/api/me", null);
            }
            assertEquals(version + 1, credentialVersion(id));
            try (var fresh = new Browser()) {
                fresh.login(initiating.email, changePassword ? REPLACEMENT : PASSWORD);
                assertEquals(id, fresh.get("/api/me").get("id").asLong());
                assertEquals(2, fresh.get("/api/my/prefs").get("sleepSchedule").asInt());
                fresh.expect(200, "GET", media, null);
            }
            assertEquals(2, count("SELECT COUNT(*) FROM messages WHERE room_id=?", room));
            assertEquals(2, count("SELECT COUNT(*) FROM chat_members WHERE room_id=?", room));
        }
    }

    @ParameterizedTest
    @CsvSource({"change-password,change-password", "change-password,reset", "change-password,logout-all",
            "logout-all,reset", "logout-all,logout-all"})
    void overlappingAccountSecurityOperationsCannotReuseARevokedVersion(String action, String competitor) throws Exception {
        String email = email();
        long id = seed(email, true);
        long version = credentialVersion(id);
        String token = seedRecoveryGrant(id);
        String alternate = "Alternative-synthetic-password";
        try (var first = new Browser(); var second = new Browser(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            first.login(email, PASSWORD);
            if (!"reset".equals(competitor)) second.login(email, PASSWORD);
            var payload = switch (competitor) {
                case "change-password" -> passwordChange(PASSWORD, alternate, alternate);
                case "reset" -> Map.of("token", token, "newPassword", alternate);
                default -> null;
            };
            var start = new CountDownLatch(1);
            var direct = workers.submit(() -> {
                assertTrue(start.await(3, TimeUnit.SECONDS));
                var body = "change-password".equals(action) ? passwordChange(PASSWORD, REPLACEMENT, REPLACEMENT) : null;
                return first.call("POST", "/api/auth/" + action, body, true).statusCode();
            });
            var competing = workers.submit(() -> {
                assertTrue(start.await(3, TimeUnit.SECONDS));
                return second.call("POST", "/api/auth/" + competitor, payload, true).statusCode();
            });
            start.countDown();
            int directStatus = direct.get(5, TimeUnit.SECONDS);
            int competingStatus = competing.get(5, TimeUnit.SECONDS);
            if (directStatus == 204) assertEquals("reset".equals(competitor) ? 400 : 401, competingStatus);
            else {
                assertEquals(401, directStatus);
                assertEquals(204, competingStatus);
            }
            assertEquals(version + 1, credentialVersion(id));
            String winningPassword = PASSWORD;
            if (directStatus == 204 && "change-password".equals(action)) winningPassword = REPLACEMENT;
            if (competingStatus == 204 && !"logout-all".equals(competitor)) winningPassword = alternate;
            try (var fresh = new Browser()) {
                fresh.login(email, winningPassword);
                assertEquals(id, fresh.get("/api/me").get("id").asLong());
            }
        }
    }

    @Test
    void overlappingLocalLoginCannotRetainTheOldPasswordVersion() throws Exception {
        String email = email();
        long id = seed(email, true);
        long version = credentialVersion(id);
        try (var signingIn = new Browser(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var login = new TransactionTemplate(transactionManager).execute(status -> {
                jdbc.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE", Long.class, id);
                var attempt = workers.submit(() -> signingIn.call("POST", "/api/auth/login",
                        Map.of("email", email, "password", PASSWORD), true));
                assertThrows(java.util.concurrent.TimeoutException.class, () -> attempt.get(180, TimeUnit.MILLISECONDS));
                accountSecurity.changePassword(TestAccountSessions.local(id, email, version), "synthetic-test",
                        PASSWORD, REPLACEMENT, REPLACEMENT);
                return attempt;
            });
            assertEquals(401, login.get(5, TimeUnit.SECONDS).statusCode());
            signingIn.expect(401, "GET", "/api/me", null);
            signingIn.login(email, REPLACEMENT);
            assertEquals(id, signingIn.get("/api/me").get("id").asLong());
            assertEquals(version + 1, credentialVersion(id));
        }
    }

    private long credentialVersion(long id) {
        return count("SELECT credential_version FROM users WHERE id=?", id);
    }

    private String seedRecoveryGrant(long id) {
        String token = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
        jdbc.update("UPDATE users SET reset_token_digest=SHA2(?,256), reset_digest_expires_at=UTC_TIMESTAMP(3)+INTERVAL 10 MINUTE WHERE id=?",
                token, id);
        return token;
    }

    private static Map<String, String> passwordChange(String current, String replacement, String confirmation) {
        return Map.of("currentPassword", current, "newPassword", replacement, "confirmPassword", confirmation);
    }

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
            assertTrue(recipient.get("/api/users/me/public-id").get("publicId").asString().matches("ULK(?:-[0-9A-F]{4}){5}"));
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
    void deepAdminDirectoryPreservesLiteralSubstringOrderAndTotals() throws Exception {
        String fixture = "perf-directory-regression";
        jdbc.update("""
                INSERT INTO users(email,name,status,role,auth_provider)
                WITH RECURSIVE numbers(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM numbers WHERE n<501)
                SELECT CONCAT(?, '-', n, '-', copies.copy, '@example.invalid'),
                       CONCAT('Synthetic literal %_ ', n), 'TEMP_BLOCKED', 'STUDENT', 'LOCAL'
                FROM numbers CROSS JOIN (SELECT 0 AS copy UNION ALL SELECT 1) copies
                """, fixture);
        try (var staff = new Browser()) {
            staff.login(STAFF, PASSWORD);
            var page = staff.get("/api/admin/users?query=%25_&status=TEMP_BLOCKED&role=STUDENT&page=200&size=5");
            var expected = jdbc.queryForList("""
                    SELECT id FROM users WHERE email LIKE ? ORDER BY id LIMIT 5 OFFSET 1000
                    """, Long.class, fixture + "%");
            assertEquals(1002, page.path("totalItems").asInt());
            assertEquals(201, page.path("totalPages").asInt());
            assertEquals(2, page.path("items").size());
            assertEquals(expected.get(0), page.path("items").get(0).path("id").asLong());
            assertEquals(expected.get(1), page.path("items").get(1).path("id").asLong());
            assertEquals(0, staff.get("/api/admin/users?query=%25_&status=TEMP_BLOCKED&role=STUDENT&page=201&size=5")
                    .path("items").size());
        } finally {
            jdbc.update("DELETE FROM user_public_ids WHERE user_id IN (SELECT id FROM users WHERE email LIKE ?)", fixture + "%");
            jdbc.update("DELETE FROM users WHERE email LIKE ?", fixture + "%");
        }
    }

    @Test
    void privilegedAuditRecordsRoleStatusAndDenialAndSurvivesClosure() throws Exception {
        String address = email();
        long studentId = seed(address, true);
        String user = "/api/admin/users/" + studentId;
        try (var staff = new Browser(); var student = new Browser(); var restored = new Browser()) {
            staff.login(STAFF, PASSWORD);
            student.login(address, PASSWORD);
            student.expect(403, "PATCH", user + "/role", Map.of("role", "ADMIN"));
            assertEquals(403, staff.call("PATCH", user + "/status", Map.of("status", "BANNED"), false).statusCode());
            staff.expect(200, "PATCH", user + "/role", Map.of("role", "ADMIN"));
            staff.expect(200, "PATCH", user + "/role", Map.of("role", "STUDENT"));
            staff.expect(200, "PATCH", user + "/status", Map.of("status", "TEMP_BLOCKED"));
            staff.expect(200, "PATCH", user + "/status", Map.of("status", "TEMP_BLOCKED"));
            staff.expect(200, "PATCH", user + "/status", Map.of("status", "ACTIVE"));
            var page = staff.get("/api/admin/users?query=" + address + "&page=0&size=1");
            assertEquals(studentId, page.path("items").get(0).path("id").asLong());
            assertEquals(1, page.path("totalItems").asInt());
            assertEquals(0, staff.get("/api/admin/users?query=" + address + "&page=1&size=1").path("items").size());

            assertEquals(2, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND actor_kind='STAFF'
                    AND actor_id=? AND action='ACCOUNT_ROLE_CHANGE' AND outcome='SUCCESS' AND from_state<>to_state
                    """, studentId, STAFF_ID));
            assertEquals(1, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND action='ACCOUNT_STATUS_CHANGE'
                    AND actor_id=? AND outcome='SUCCESS' AND from_state='ACTIVE' AND to_state='TEMP_BLOCKED'
                    """, studentId, STAFF_ID));
            assertEquals(1, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND action='ACCOUNT_STATUS_CHANGE'
                    AND actor_id=? AND outcome='SUCCESS' AND from_state='TEMP_BLOCKED' AND to_state='ACTIVE'
                    """, studentId, STAFF_ID));
            assertEquals(1, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND action='ACCOUNT_STATUS_CHANGE'
                    AND actor_id=? AND outcome='NO_CHANGE'
                    """, studentId, STAFF_ID));
            assertEquals(1, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND action='ACCOUNT_STATUS_CHANGE'
                    AND actor_id=? AND outcome='DENIED' AND reason_code='ACCESS_DENIED'
                    """, studentId, STAFF_ID));
            long before = count("SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND target_kind='ACCOUNT'", studentId);
            student.expect(401, "GET", "/api/me", null);
            restored.login(address, PASSWORD);
            var notices = restored.get("/api/notifications");
            assertEquals(2, notices.path("unreadCount").asInt());
            assertEquals("ACCOUNT_RESTORED", notices.path("items").get(0).path("kind").asText());
            assertEquals("ACCOUNT_RESTRICTED", notices.path("items").get(1).path("kind").asText());
            restored.expect(204, "POST", DELETE_ACCOUNT, deletion(PASSWORD));
            assertEquals(0, count("SELECT COUNT(*) FROM user_notification WHERE recipient_id=?", studentId));
            restored.expect(401, "GET", user, null);
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND status='DELETED' AND email IS NULL", studentId));
            assertEquals(before, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND target_kind='ACCOUNT'
                    AND outcome IN ('SUCCESS','NO_CHANGE','DENIED') AND action<>'USER_DETAIL_READ'
                    """, studentId));
            assertEquals(1, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND action='ACCOUNT_ROLE_CHANGE'
                    AND actor_kind='SYSTEM' AND actor_id IS NULL AND outcome='DENIED' AND reason_code='ACCESS_DENIED'
                    """, studentId));
        }
    }

    @Test
    void privilegedAuditAttributesAutomaticRestrictionToSystem() throws Exception {
        String address = email();
        long target = seed(address, true);
        try (var affected = new Browser()) {
            affected.login(address, PASSWORD);
            for (int i = 0; i < appProps.getReportThreshold(); i++) {
                String reporter = email();
                seed(reporter, true);
                try (var browser = new Browser()) {
                    browser.login(reporter, PASSWORD);
                    String route = i % 2 == 0 ? "/api/safety/report/" : "/api/reports/";
                    browser.expect(200, "POST", route + target, Map.of("reason", "Synthetic threshold test"));
                }
            }
            affected.expect(401, "GET", "/api/me", null);
            assertEquals(1, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND action='AUTOMATED_RESTRICTION'
                    AND actor_kind='SYSTEM' AND actor_id IS NULL AND outcome='SUCCESS'
                    AND from_state='ACTIVE' AND to_state='TEMP_BLOCKED' AND reason_code='REPORT_THRESHOLD'
                    """, target));
        }
    }

    @Test
    void privilegedAuditRecordsOneConcurrentResolutionAndAttributesHoldActions() throws Exception {
        String address = email();
        long target = seed(address, true);
        String reporterAddress = email();
        long reporter = seed(reporterAddress, true);
        jdbc.update("INSERT INTO reports (reporter_user_id,reported_user_id,reason,status) VALUES (?,?,'Synthetic private narrative','OPEN')",
                reporter, target);
        long reportId = count("SELECT id FROM reports WHERE reported_user_id=?", target);
        String route = "/api/admin/reports/" + reportId + "/resolve";
        String privateNote = "Synthetic private case note";
        try (var staff = new Browser(); var second = new Browser(); var workers = Executors.newFixedThreadPool(2)) {
            staff.login(STAFF, PASSWORD);
            second.login(STAFF, PASSWORD);
            Map<String, String> body = Map.of("action", "NO_ACTION", "note", privateNote);
            var first = workers.submit(() -> staff.call("POST", route, body, true).statusCode());
            var next = workers.submit(() -> second.call("POST", route, body, true).statusCode());
            assertEquals(java.util.Set.of(200, 409), java.util.Set.of(first.get(8, TimeUnit.SECONDS), next.get(8, TimeUnit.SECONDS)));
            long caseId = count("SELECT id FROM moderation_cases WHERE reported_user_id=?", target);
            assertEquals(2, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE subject_account_id=? AND actor_id=?
                    AND action IN ('REPORT_RESOLVE','MODERATION_DECISION') AND outcome='SUCCESS' AND reason_code='NO_ACTION'
                    """, target, STAFF_ID));
            assertEquals(1, count("""
                    SELECT COUNT(DISTINCT correlation_id) FROM privileged_audit_event WHERE subject_account_id=?
                    AND action IN ('REPORT_RESOLVE','MODERATION_DECISION')
                    """, target));
            assertEquals(1, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND actor_id=?
                    AND action='REPORT_RESOLVE' AND outcome='DENIED' AND reason_code='CONFLICT'
                    """, reportId, STAFF_ID));
            String hold = "/api/admin/cases/" + caseId + "/reenrollment-hold";
            staff.expect(204, "POST", hold, Map.of("reason", privateNote));
            staff.expect(204, "POST", hold + "/release", Map.of("reason", privateNote));
            assertEquals(2, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_kind='CASE' AND target_id=?
                    AND subject_account_id=? AND actor_id=? AND action IN ('HOLD_PLACE','HOLD_RELEASE') AND outcome='SUCCESS'
                    """, caseId, target, STAFF_ID));
            String recorded = jdbc.queryForList("SELECT * FROM privileged_audit_event WHERE subject_account_id=?", target).toString();
            assertFalse(recorded.contains(privateNote));
            assertFalse(recorded.contains(address));
            assertFalse(recorded.contains("Synthetic private narrative"));
            try (var reporterBrowser = new Browser(); var reportedBrowser = new Browser()) {
                reporterBrowser.login(reporterAddress, PASSWORD);
                var notices = reporterBrowser.get("/api/notifications");
                assertEquals(1, notices.path("unreadCount").asInt());
                assertEquals("REPORT_RESOLVED", notices.path("items").get(0).path("kind").asText());
                assertFalse(notices.toString().contains(privateNote));
                assertFalse(notices.toString().contains("Synthetic private narrative"));
                assertFalse(notices.toString().contains(address));
                reportedBrowser.login(address, PASSWORD);
                assertEquals(0, reportedBrowser.get("/api/notifications").path("unreadCount").asInt());
            }
        }
    }

    @Test
    void privilegedAuditRecordsOnlyStaffExceptionsForProfileSummaryAndMedia() throws Exception {
        String address = email();
        long user = seed(address, true);
        try (var staff = new Browser(); var student = new Browser(); var peer = new Browser()) {
            staff.login(STAFF, PASSWORD);
            student.login(address, PASSWORD);
            String peerAddress = email();
            seed(peerAddress, true);
            peer.login(peerAddress, PASSWORD);
            var response = student.upload(UploadTestSupport.image("png"));
            assertEquals(200, response.statusCode());
            String media = JSON.readTree(response.body()).path("url").asString();
            String full = "/api/profiles/" + user;
            String summary = "/api/users/" + user;
            for (String path : List.of(full, summary, media)) {
                staff.expect(200, "GET", path, null);
                peer.expect(200, "GET", path, null);
            }
            assertEquals(0, count("SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND outcome='DISCLOSURE_INITIATED'", user));
            jdbc.update("UPDATE profiles SET phone='555-0100' WHERE user_id=?", user);
            assertEquals("555-0100", staff.get(full).path("phone").asString());
            assertFalse(peer.get(full).hasNonNull("phone"));
            assertEquals(1, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND actor_id=?
                    AND action='PROFILE_EXCEPTION_READ' AND outcome='DISCLOSURE_INITIATED'
                    """, user, STAFF_ID));
            student.expect(200, "POST", "/api/safety/block/" + STAFF_ID, null);
            for (String path : List.of(full, summary, media)) staff.expect(200, "GET", path, null);
            assertEquals(3, count("""
                    SELECT COUNT(DISTINCT action) FROM privileged_audit_event WHERE target_id=? AND actor_id=?
                    AND outcome='DISCLOSURE_INITIATED' AND action IN
                    ('PROFILE_EXCEPTION_READ','USER_SUMMARY_EXCEPTION_READ','PROFILE_MEDIA_EXCEPTION_READ')
                    """, user, STAFF_ID));
            failAuditInsert();
            staff.expect(503, "GET", media, null);
            peer.expect(200, "GET", media, null);
        }
    }

    @Test
    void privilegedAuditInsertFailureRollsBackAndMakesSensitiveReadsUnavailable() throws Exception {
        String address = email();
        long user = seed(address, true);
        try (var staff = new Browser(); var student = new Browser()) {
            staff.login(STAFF, PASSWORD);
            student.login(address, PASSWORD);
            long version = credentialVersion(user);
            failAuditInsert();
            String path = "/api/admin/users/" + user;
            var failed = staff.expect(503, "PATCH", path + "/status", Map.of("status", "BANNED"));
            assertFalse(failed.body().contains("test-only persistence failure"));
            assertEquals(version, credentialVersion(user));
            assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND status='ACTIVE'", user));
            student.expect(200, "GET", "/api/me", null);
            var read = staff.expect(503, "GET", path, null);
            assertFalse(read.body().contains(address));
            assertEquals(0, count("SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND actor_id=?", user, STAFF_ID));
        }
    }

    @Test
    void followUpConcurrentReportsPreserveTheFirstDecisionOnTheSharedCase() throws Exception {
        long target = seed(email(), true);
        long first = openReport(seed(email(), true), target);
        long second = openReport(seed(email(), true), target);
        jdbc.update("INSERT INTO moderation_cases(reported_user_id,status,action) VALUES (?,'OPEN','TEMP_BLOCK')", target);
        long sharedCase = count("SELECT id FROM moderation_cases WHERE reported_user_id=?", target);

        var snapshotReady = new CountDownLatch(1);
        var firstCommitted = new CountDownLatch(1);
        var snapshotConnection = new AtomicReference<Long>();
        try (var staff = new Browser(); var worker = Executors.newSingleThreadExecutor()) {
            staff.login(STAFF, PASSWORD);
            var resolution = new AdminReportController.ResolveRequest();
            resolution.action = "TEMP_BLOCK";
            resolution.note = "Second decision";
            var principal = TestAccountSessions.local(STAFF_ID, STAFF, credentialVersion(STAFF_ID));

            var secondResolution = worker.submit(() -> repeatableRead().execute(status -> {
                assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                assertEquals("REPEATABLE-READ", jdbc.queryForObject("SELECT @@session.transaction_isolation", String.class));
                assertEquals("OPEN", entityManager.find(ModerationCase.class, sharedCase).getStatus());
                snapshotConnection.set(count("SELECT CONNECTION_ID()"));
                snapshotReady.countDown();
                try {
                    awaitGate(firstCommitted);
                    assertEquals("OPEN", entityManager.find(ModerationCase.class, sharedCase).getStatus());
                    var attributes = new ServletRequestAttributes(new MockHttpServletRequest());
                    RequestContextHolder.setRequestAttributes(attributes);
                    try {
                        return adminReportController.resolve(principal, second, resolution).getStatusCode().value();
                    } finally {
                        RequestContextHolder.resetRequestAttributes();
                        attributes.requestCompleted();
                    }
                } finally {
                    System.out.printf("FU01 shared-case snapshot connection=%d isolation=REPEATABLE-READ%n", snapshotConnection.get());
                }
            }));
            try {
                awaitGate(snapshotReady);
                assertNotEquals(snapshotConnection.get(), count("SELECT CONNECTION_ID()"));
                staff.expect(200, "POST", "/api/admin/reports/" + first + "/resolve",
                        Map.of("action", "NO_ACTION", "note", "First decision"));
                assertEquals("NO_ACTION", jdbc.queryForObject("SELECT action FROM moderation_cases WHERE id=?", String.class, sharedCase));
            } finally {
                firstCommitted.countDown();
            }
            assertEquals(200, secondResolution.get(10, TimeUnit.SECONDS));
        }

        var rows = jdbc.queryForList("""
                SELECT target_id, action, actor_id, outcome, from_state, to_state, reason_code,
                    BIN_TO_UUID(correlation_id) AS correlation
                FROM privileged_audit_event WHERE subject_account_id=? ORDER BY occurred_at,action
                """, target);
        var retained = jdbc.queryForMap("""
                SELECT action, resolution_note, resolved_by_user_id FROM moderation_cases WHERE id=?
                """, sharedCase);
        System.out.printf("FU01 shared-case %d final=%s audit=%s%n", sharedCase, retained, rows);
        assertEquals("NO_ACTION", retained.get("action"));
        assertEquals("First decision", retained.get("resolution_note"));
        assertEquals(STAFF_ID, ((Number) retained.get("resolved_by_user_id")).longValue());
        assertEquals(2, count("SELECT COUNT(*) FROM reports WHERE id IN (?,?) AND status='RESOLVED'", first, second));
        assertEquals(1, count("""
                SELECT COUNT(*) FROM privileged_audit_event WHERE subject_account_id=? AND action='MODERATION_DECISION'
                  AND from_state='OPEN' AND to_state='RESOLVED' AND outcome='SUCCESS'
                """, target));
        assertEquals(1, count("""
                SELECT COUNT(*) FROM privileged_audit_event WHERE subject_account_id=? AND action='MODERATION_DECISION'
                  AND from_state IS NULL AND target_id<>? AND reason_code='TEMP_BLOCK' AND outcome='SUCCESS'
                """, target, sharedCase));
        assertEquals(2, count("""
                SELECT COUNT(*) FROM privileged_audit_event AS r JOIN privileged_audit_event AS c USING(correlation_id)
                WHERE r.target_id IN (?,?) AND r.action='REPORT_RESOLVE' AND c.action='MODERATION_DECISION'
                  AND r.actor_id=? AND c.actor_id=r.actor_id AND r.reason_code=c.reason_code
                  AND r.outcome='SUCCESS' AND c.outcome='SUCCESS'
                """, first, second, STAFF_ID));
        assertEquals(2, count("""
                SELECT COUNT(DISTINCT correlation_id) FROM privileged_audit_event
                WHERE target_id IN (?,?) AND action='REPORT_RESOLVE'
                """, first, second));
    }

    @Test
    void followUpCaseAuditFailureRollsBackTheReportAccountAndExistingCase() throws Exception {
        long target = seed(email(), true);
        long report = openReport(seed(email(), true), target);
        long before = credentialVersion(target);
        jdbc.update("INSERT INTO moderation_cases(reported_user_id,status,action) VALUES (?,'OPEN','TEMP_BLOCK')", target);
        long caseId = count("SELECT id FROM moderation_cases WHERE reported_user_id=?", target);
        var inserts = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(call -> {
            if (inserts.incrementAndGet() == 3) throw new DataAccessResourceFailureException("Synthetic final audit failure");
            return call.callRealMethod();
        }).when(auditJdbc).sql(argThat(AuthBMySqlIntegrationTest::isAuditInsert));
        try (var staff = new Browser()) {
            staff.login(STAFF, PASSWORD);
            staff.expect(503, "POST", "/api/admin/reports/" + report + "/resolve",
                    Map.of("action", "BAN", "note", "Uncommitted decision"));
        }
        assertEquals(3, inserts.get());
        assertEquals(before, credentialVersion(target));
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM users WHERE id=?", String.class, target));
        assertEquals("OPEN", jdbc.queryForObject("SELECT status FROM reports WHERE id=?", String.class, report));
        assertEquals(1, count("""
                SELECT COUNT(*) FROM moderation_cases WHERE id=? AND status='OPEN' AND action='TEMP_BLOCK'
                  AND resolution_note IS NULL AND resolved_by_user_id IS NULL
                """, caseId));
        assertEquals(0, count("""
                SELECT COUNT(*) FROM privileged_audit_event WHERE subject_account_id=? OR
                  (target_kind='ACCOUNT' AND target_id=?)
                """, target, target));
        System.out.printf("FU01 final-audit rollback account=%d version=%d report=%d OPEN case=%d OPEN audit=0%n",
                target, before, report, caseId);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void followUpThresholdUsesRestoredStateDespiteStaleManagedAccount(boolean failAudit) throws Exception {
        String address = email();
        long target = seed(address, true);
        String reporterAddress = email();
        long reporter = seed(reporterAddress, true);
        long reporterVersion = credentialVersion(reporter);
        for (int i = 1; i < appProps.getReportThreshold(); i++) openReport(seed(email(), true), target);
        int threshold = appProps.getReportThreshold();
        long peer = seed(email(), true);
        jdbc.update("INSERT INTO chat_rooms () VALUES ()");
        long room = count("SELECT MAX(id) FROM chat_rooms");
        jdbc.update("INSERT INTO chat_members (room_id,user_id) VALUES (?,?), (?,?)", room, target, room, peer);

        var snapshotReady = new CountDownLatch(1);
        var restored = new CountDownLatch(1);
        var snapshotVersion = new AtomicReference<Long>();
        var snapshotConnection = new AtomicReference<Long>();
        long liveVersion;
        long liveRowVersion;
        try (var staff = new Browser(); var affected = new Browser(); var worker = Executors.newSingleThreadExecutor()) {
            staff.login(STAFF, PASSWORD);
            String statusPath = "/api/admin/users/" + target + "/status";
            staff.expect(200, "PATCH", statusPath, Map.of("status", "TEMP_BLOCKED"));

            var reporting = worker.submit(() -> repeatableRead().execute(tx -> {
                assertTrue(TransactionSynchronizationManager.isActualTransactionActive());
                assertEquals("REPEATABLE-READ", jdbc.queryForObject("SELECT @@session.transaction_isolation", String.class));
                var managed = entityManager.find(AppUser.class, target);
                assertEquals("TEMP_BLOCKED", managed.getStatus());
                snapshotVersion.set(managed.getCredentialVersion());
                snapshotConnection.set(count("SELECT CONNECTION_ID()"));
                snapshotReady.countDown();
                awaitGate(restored);
                assertEquals("TEMP_BLOCKED", managed.getStatus());
                var principal = TestAccountSessions.local(reporter, reporterAddress, reporterVersion);
                return safety.report(currentUser.requireUser(principal), target, "Synthetic threshold").getId();
            }));
            try {
                awaitGate(snapshotReady);
                assertNotEquals(snapshotConnection.get(), count("SELECT CONNECTION_ID()"));
                staff.expect(200, "PATCH", statusPath, Map.of("status", "ACTIVE"));
                liveVersion = credentialVersion(target);
                assertEquals(snapshotVersion.get() + 1, liveVersion);
                affected.login(address, PASSWORD);
                // Login updates the row revision, so measure from the established session.
                liveRowVersion = count("SELECT account_row_version FROM users WHERE id=?", target);
                try (var socket = connectRaw(affected)) {
                    socket.send(subscribeFrame(room));
                    waitFor(() -> brokerSubscriptions(room) == 1);
                    if (failAudit) failAuditInsert();
                    restored.countDown();
                    if (failAudit) {
                        var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> reporting.get(10, TimeUnit.SECONDS));
                        assertEquals(503, assertInstanceOf(ResponseStatusException.class, failure.getCause()).getStatusCode().value());
                    } else {
                        assertNotNull(reporting.get(10, TimeUnit.SECONDS));
                    }
                    var account = jdbc.queryForMap("SELECT status,credential_version,account_row_version FROM users WHERE id=?", target);
                    var audit = jdbc.queryForList("""
                            SELECT actor_kind,actor_id,from_state,to_state,outcome,reason_code FROM privileged_audit_event
                            WHERE target_id=? AND action='AUTOMATED_RESTRICTION'
                            """, target);
                    System.out.printf("FU01 threshold target=%d snapshot=TEMP_BLOCKED/%d connection=%d isolation=REPEATABLE-READ "
                                    + "restored=ACTIVE/%d/%d auditFailure=%s final=%s audit=%s%n",
                            target, snapshotVersion.get(), snapshotConnection.get(), liveVersion, liveRowVersion, failAudit, account, audit);
                    if (failAudit) {
                        assertEquals("ACTIVE", account.get("status"));
                        assertEquals(liveVersion, credentialVersion(target));
                        assertEquals(liveRowVersion, ((Number) account.get("account_row_version")).longValue());
                        assertTrue(audit.isEmpty());
                        affected.expect(200, "GET", "/api/me", null);
                        assertEquals(1, brokerSubscriptions(room));
                    } else {
                        assertEquals("TEMP_BLOCKED", account.get("status"));
                        assertEquals(liveVersion + 1, credentialVersion(target));
                        assertEquals(liveRowVersion + 1, ((Number) account.get("account_row_version")).longValue());
                        assertEquals(1, audit.size());
                        assertEquals("SYSTEM", audit.getFirst().get("actor_kind"));
                        assertNull(audit.getFirst().get("actor_id"));
                        assertEquals("ACTIVE", audit.getFirst().get("from_state"));
                        assertEquals("TEMP_BLOCKED", audit.getFirst().get("to_state"));
                        assertEquals("SUCCESS", audit.getFirst().get("outcome"));
                        assertEquals("REPORT_THRESHOLD", audit.getFirst().get("reason_code"));
                        affected.expect(401, "GET", "/api/me", null);
                        socket.closed.handle((code, failure) -> null).get(5, TimeUnit.SECONDS);
                        waitFor(() -> brokerSubscriptions(room) == 0);
                    }
                    assertEquals(failAudit ? threshold - 1 : threshold,
                            count("SELECT COUNT(*) FROM reports WHERE reported_user_id=?", target));
                    assertEquals(failAudit ? 0 : 1, count("""
                            SELECT COUNT(*) FROM moderation_cases WHERE reported_user_id=? AND status='OPEN' AND action='TEMP_BLOCK'
                            """, target));
                }
            } finally {
                restored.countDown();
            }
        }
    }

    @Test
    void followUpAuditsDeniedAdminGetAndHead() throws Exception {
        String address = email();
        long target = seed(address, true);
        try (var student = new Browser(); var staff = new Browser()) {
            student.login(address, PASSWORD);
            String path = "/api/admin/users/" + target;
            for (String method : List.of("GET", "HEAD")) {
                assertEquals(403, student.call(method, path, null, false).statusCode());
            }
            assertEquals(2, count("""
                    SELECT COUNT(DISTINCT correlation_id) FROM privileged_audit_event
                    WHERE target_id=? AND action='USER_DETAIL_READ' AND outcome='DENIED' AND reason_code='ACCESS_DENIED'
                    """, target));
            staff.login(STAFF, PASSWORD);
            assertEquals(200, staff.call("HEAD", path, null, false).statusCode());
            assertEquals(1, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND actor_id=?
                      AND action='USER_DETAIL_READ' AND outcome='DISCLOSURE_INITIATED'
                    """, target, STAFF_ID));
        }
    }

    @Test
    void followUpMediaAuditsOnlyStaffExceptionFailuresWithoutRetryingAnUnavailableAuditStore() throws Exception {
        String address = email();
        long target = seed(address, true);
        String otherAddress = email();
        seed(otherAddress, true);
        try (var student = new Browser(); var ordinary = new Browser(); var staff = new Browser()) {
            student.login(address, PASSWORD);
            ordinary.login(otherAddress, PASSWORD);
            staff.login(STAFF, PASSWORD);
            var upload = student.upload(UploadTestSupport.image("png"));
            assertEquals(200, upload.statusCode());
            String path = JSON.readTree(upload.body()).path("url").asString();
            student.expect(200, "POST", "/api/safety/block/" + STAFF_ID, null);
            staff.expect(200, "GET", path, null);
            assertEquals(1, count("""
                    SELECT COUNT(*) FROM privileged_audit_event WHERE target_id=? AND actor_id=?
                      AND action='PROFILE_MEDIA_EXCEPTION_READ' AND outcome='DISCLOSURE_INITIATED'
                    """, target, STAFF_ID));

            var writes = new java.util.concurrent.atomic.AtomicInteger();
            doAnswer(call -> {
                writes.incrementAndGet();
                throw new DataAccessResourceFailureException("Synthetic inaccessible audit store");
            }).when(auditJdbc).sql(argThat(AuthBMySqlIntegrationTest::isAuditInsert));
            var denied = staff.expect(503, "GET", path, null);
            assertFalse(denied.body().contains(path));
            assertEquals(1, writes.get(), "Required insert failure must suppress a second attempt");
            doAnswer(call -> {
                writes.incrementAndGet();
                return call.callRealMethod();
            }).when(auditJdbc).sql(argThat(AuthBMySqlIntegrationTest::isAuditInsert));

            String unreferenced = path.replaceFirst("[^.]+$", path.endsWith(".jpg") ? "png" : "jpg");
            assertNotEquals(path, unreferenced);
            staff.expect(404, "GET", unreferenced, null);
            var file = Path.of(appProps.getUploadsDir()).resolve(path.substring("/uploads/".length())).normalize();
            assertTrue(file.startsWith(Path.of(appProps.getUploadsDir()).normalize()));
            Files.delete(file);
            var missing = staff.expect(404, "GET", path, null);
            assertFalse(missing.body().contains(path));
            ordinary.expect(404, "GET", path, null);
            assertEquals(3, writes.get(), "One required attempt and two staff-specific denials");
            var failures = jdbc.queryForList("""
                    SELECT * FROM privileged_audit_event WHERE target_id=? AND actor_id=?
                      AND action='PROFILE_MEDIA_EXCEPTION_READ' AND outcome='DENIED' AND reason_code='NOT_FOUND'
                    """, target, STAFF_ID);
            assertEquals(2, failures.size());
            assertFalse(failures.toString().contains(path));
            assertFalse(failures.toString().contains(file.getFileName().toString()));
        }
    }

    private TransactionTemplate repeatableRead() {
        var tx = new TransactionTemplate(transactionManager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.setTimeout(15);
        return tx;
    }

    private static void awaitGate(CountDownLatch latch) {
        try {
            assertTrue(latch.await(8, TimeUnit.SECONDS), "Concurrency test gate timed out");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private long openReport(long reporter, long target) {
        jdbc.update("INSERT INTO reports(reporter_user_id,reported_user_id,reason,status) VALUES (?,?,'Synthetic report','OPEN')",
                reporter, target);
        return count("SELECT id FROM reports WHERE reporter_user_id=? AND reported_user_id=?", reporter, target);
    }

    private static boolean isAuditInsert(String sql) {
        return sql != null && sql.contains("INSERT INTO privileged_audit_event");
    }

    private void failAuditInsert() {
        doThrow(new DataAccessResourceFailureException("test-only persistence failure"))
                .when(auditJdbc).sql(argThat(AuthBMySqlIntegrationTest::isAuditInsert));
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
            var response = http.send(request.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(payload), StandardCharsets.UTF_8)).build(),
                    HttpResponse.BodyHandlers.ofString());
            // Max-Age makes java.net use legacy quoted RFC 2965 cookies. Simulate a browser's RFC 6265 request.
            cookies.getCookieStore().getCookies().forEach(cookie -> cookie.setVersion(0));
            return response;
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

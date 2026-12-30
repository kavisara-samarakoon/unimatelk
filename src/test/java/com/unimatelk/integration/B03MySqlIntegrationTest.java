package com.unimatelk.integration;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.ConnectionPurpose;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.service.ChatService;
import com.unimatelk.service.MatchRequestService;
import com.unimatelk.service.MatchRequestTransactions;
import com.unimatelk.service.SafetyService;
import com.unimatelk.support.UploadTestSupport;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = B03MySqlIntegrationTest.DatabaseGuard.class)
@Import(B03MySqlIntegrationTest.SessionExpiryEndpoint.class)
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class B03MySqlIntegrationTest {
    private static final Map<String, String> FRIEND_REQUEST = Map.of("purpose", "SOCIAL");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static Path uploads;
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired AppUserRepository users;
    @Autowired MatchRequestService requests;
    @Autowired MatchRequestTransactions matchTransactions;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ChatService chat;
    @Autowired SafetyService safety;

    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> roomIds = new ArrayList<>();

    static class DatabaseGuard implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override
        public void initialize(ConfigurableApplicationContext context) {
            var properties = new HashMap<>(B02MySqlIntegrationTest.validateDisposableConfig(System.getenv()));
            context.getEnvironment().addActiveProfile("local-migrate");
            String url = (String) properties.get("spring.datasource.url");
            if (!url.matches("jdbc:mysql://(?:127\\.0\\.0\\.1|localhost):[0-9]+/[A-Za-z0-9_]+")) {
                throw new IllegalStateException("A plain disposable loopback JDBC URL is required");
            }
            try {
                uploads = Files.createTempDirectory("unimatelk-b03-uploads-");
            } catch (IOException failure) {
                throw new IllegalStateException("Could not create disposable uploads directory", failure);
            }
            properties.put("spring.flyway.url", url);
            properties.put("spring.flyway.user", properties.get("spring.datasource.username"));
            properties.put("spring.flyway.password", properties.get("spring.datasource.password"));
            properties.put("spring.flyway.enabled", true);
            properties.put("app.uploads-dir", uploads.toString());
            properties.put("app.recovery.enabled", false);
            properties.put("server.address", "127.0.0.1");
            properties.put("spring.jpa.open-in-view", false);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("b03-disposable", properties));
        }
    }

    @TestComponent
    @RestController
    static class SessionExpiryEndpoint {
        @PostMapping("/api/b03-test/expire-soon")
        void expire(HttpServletRequest request) {
            request.getSession(false).setMaxInactiveInterval(1);
        }
    }

    @AfterEach
    void removeSyntheticRows() {
        roomIds.forEach(id -> jdbc.update("delete from chat_rooms where id = ?", id));
        userIds.forEach(id -> jdbc.update("DELETE FROM user_notification WHERE recipient_id=? OR peer_id=?", id, id));
        userIds.forEach(id -> jdbc.update("DELETE FROM user_public_ids WHERE user_id=?", id));
        userIds.forEach(id -> jdbc.update("delete from users where id = ?", id));
    }

    @AfterAll
    static void removeSyntheticUploads() throws IOException {
        if (uploads == null) return;
        try (var paths = Files.walk(uploads)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }

    @Test
    void realHttpAndStompJourneyIncludingPrivateImageAndRevocation() throws Exception {
        Client alice = signup("Alice");
        Client bob = signup("Bob");
        Client outsider = signup("Outsider");
        Client unrelated = signup("Unrelated");
        for (Client client : List.of(alice, bob, outsider, unrelated)) {
            client.call(200, "PUT", "/api/my/profile", Map.of("campus", "Synthetic campus"));
            client.call(200, "PUT", "/api/my/prefs", Map.of("cleanliness", 4));
        }
        long room = accept(alice, bob);
        long otherRoom = accept(outsider, unrelated);
        assertEquals(bob.id, alice.get("/api/friends").get(0).get("id").asLong());
        assertTrue(alice.get("/api/friends").get(0).get("picture").isNull());
        assertEquals(alice.id, bob.get("/api/friends").get(0).get("id").asLong());
        assertTrue(alice.get("/api/chat/rooms").get(0).get("lastMessage").isNull());
        assertEquals(0L, bob.get(history(room)).get("total").asLong());
        outsider.call(403, "GET", history(room), null);

        try (var rejected = outsider.connect(false)) {
            rejected.subscribe(room);
            rejected.await("ERROR");
        }
        try (var rejected = outsider.connect(false)) {
            rejected.send("SEND\ndestination:" + topic(room) + "\n\n{}\0");
            rejected.await("ERROR");
        }
        try (var sender = alice.connect(false); var receiver = bob.connect(true);
             var isolated = outsider.connect(false)) {
            sender.subscribe(room);
            receiver.subscribe(room);
            isolated.subscribe(otherRoom);
            exchange(sender, receiver, alice.id, room, "Synthetic delivery");
            assertNull(isolated.events.poll(250, TimeUnit.MILLISECONDS));
            exchange(receiver, sender, bob.id, room, "Synthetic reply");

            byte[] png = UploadTestSupport.image("png");
            JsonNode image = alice.upload(room, png);
            JsonNode pushed = receiver.message();
            assertEquals(image.get("id").asLong(), pushed.get("id").asLong());
            assertEquals(image.get("id").asLong(), sender.message().get("id").asLong());
            String path = image.get("attachmentUrl").asString();
            byte[] downloaded = bob.request(200, "GET", path, null, null).body();
            assertArrayEquals(png, downloaded);
            outsider.call(403, "GET", path, null);
            assertEquals(3L, bob.get(history(room)).get("total").asLong());
            assertEquals(image.get("id").asLong(), bob.get(history(room) + "?size=1")
                    .get("items").get(0).get("id").asLong());

            bob.call(200, "POST", "/api/safety/block/" + alice.id, null);
            assertEquals(0, alice.get("/api/friends").size());
            assertEquals(0, alice.get("/api/chat/rooms").size());
            alice.call(403, "GET", history(room), null);
            alice.call(403, "GET", path, null);
            sender.text(room, "Blocked message");
            sender.await("ERROR");
            assertEquals(3L, countMessages(room));

            bob.call(200, "DELETE", "/api/safety/block/" + alice.id, null);
            try (var reconnect = alice.connect(false)) {
                reconnect.subscribe(room);
                exchange(reconnect, receiver, alice.id, room, "After reconnect");
                jdbc.update("update users set status = 'TEMP_BLOCKED' where id = ?", alice.id);
                alice.call(403, "GET", history(room), null);
                alice.request(403, "POST", "/api/chat/rooms/" + room + "/image",
                        "multipart/form-data; boundary=blocked", multipart("blocked", png));
                receiver.text(room, "Inactive peer");
                receiver.await("ERROR");
                assertEquals(4L, countMessages(room));
            }
            jdbc.update("update users set status = 'ACTIVE' where id = ?", alice.id);
            try (var restored = alice.connect(false); var loggedOut = bob.connect(true)) {
                restored.subscribe(room);
                loggedOut.subscribe(room);
                exchange(loggedOut, restored, bob.id, room, "After reactivation");
                bob.call(302, "POST", "/logout", null);
                loggedOut.closed.get(5, TimeUnit.SECONDS);
                bob.call(401, "GET", history(room), null);
            }
        }
        try (var expires = alice.connect(false)) {
            expires.subscribe(room);
            alice.call(200, "POST", "/api/b03-test/expire-soon", null);
            Thread.sleep(1600); // Cross the configured one-second servlet idle timeout.
            alice.call(401, "GET", history(room), null);
            expires.closed.get(5, TimeUnit.SECONDS);
            assertEquals(5L, countMessages(room));
        }
    }

    @Test
    void requestTransitionsAndOwnershipAndRealPairConcurrency() throws Exception {
        Client first = signup("First");
        Client second = signup("Second");
        Client third = signup("Third");
        first.call(400, "POST", "/api/requests/" + first.id, FRIEND_REQUEST);
        long rejected = create(first, second);
        third.call(403, "POST", "/api/requests/" + rejected + "/accept", null);
        first.call(403, "POST", "/api/requests/" + rejected + "/reject", null);
        second.call(403, "DELETE", "/api/requests/" + rejected, null);
        assertEquals("REJECTED", second.call(200, "POST", "/api/requests/" + rejected + "/reject", null)
                .get("status").asString());
        assertEquals(rejected, create(first, second));
        assertEquals("CANCELLED", first.call(200, "DELETE", "/api/requests/" + rejected, null)
                .get("status").asString());
        assertEquals(0, second.get("/api/requests/incoming").size());

        second.call(200, "POST", "/api/safety/block/" + first.id, null);
        first.call(400, "POST", "/api/requests/" + second.id, FRIEND_REQUEST);
        second.call(200, "DELETE", "/api/safety/block/" + first.id, null);
        jdbc.update("update users set status='BANNED' where id=?", second.id);
        first.call(400, "POST", "/api/requests/" + second.id, FRIEND_REQUEST);
        jdbc.update("update users set status='ACTIVE' where id=?", second.id);

        AppUser a = users.findById(first.id).orElseThrow();
        AppUser b = users.findById(second.id).orElseThrow();
        var copies = race(() -> requests.create(a, b.getId(), ConnectionPurpose.SOCIAL).getId(),
                () -> requests.create(b, a.getId(), ConnectionPurpose.SOCIAL).getId(),
                () -> requests.create(a, b.getId(), ConnectionPurpose.SOCIAL).getId());
        assertTrue(copies.stream().allMatch(copies.getFirst()::equals));
        long pending = copies.getFirst();
        long to = jdbc.queryForObject("select to_user_id from match_requests where id=?", Long.class, pending);
        AppUser recipient = to == a.getId() ? a : b;
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(transaction -> {
            requests.accept(recipient, pending);
            transaction.setRollbackOnly();
        });
        assertEquals("PENDING", jdbc.queryForObject("select status from match_requests where id=?", String.class, pending));
        assertEquals(0, first.get("/api/chat/rooms").size());

        Callable<Boolean> accept = () -> {
            try {
                requests.accept(recipient, pending);
                return true;
            } catch (IllegalArgumentException conflict) {
                assertEquals("Request is not pending", conflict.getMessage());
                return false;
            }
        };
        assertEquals(1, race(accept, accept).stream().filter(Boolean::booleanValue).count());
        long room = first.get("/api/chat/rooms").get(0).get("roomId").asLong();
        roomIds.add(room);
        assertEquals(1, first.get("/api/friends").size());
        assertEquals(1, second.get("/api/chat/rooms").size());
        assertEquals(2L, jdbc.queryForObject("select count(*) from chat_members where room_id=?", Long.class, room));
        assertEquals(1L, jdbc.queryForObject(
                """
                select count(*) from match_requests
                where from_user_id in (?,?) and to_user_id in (?,?) and status in ('PENDING', 'ACCEPTED')
                """,
                Long.class, first.id, second.id, first.id, second.id));

        assertThrows(IllegalArgumentException.class, () -> chat.sendText(a, chat.getRoomOrThrow(room), "  "));
        assertThrows(IllegalArgumentException.class, () -> chat.sendText(a, chat.getRoomOrThrow(room), "x".repeat(2001)));
        failSendAfterConcurrentChange(tx, a, room, () -> safety.block(b, a.getId()), IllegalArgumentException.class);
        safety.unblock(b, a.getId());
        failSendAfterConcurrentChange(tx, a, room,
                () -> jdbc.update("update users set status='BANNED' where id=?", b.getId()), AccessDeniedException.class);
    }

    @Test
    void unrelatedPairsCanSendAndAcceptConcurrentlyOverHttp() throws Exception {
        for (int round = 0; round < 3; round++) {
            var senders = new ArrayList<Client>();
            var recipients = new ArrayList<Client>();
            for (int pair = 0; pair < 4; pair++) {
                senders.add(signup("Concurrent sender"));
                recipients.add(signup("Concurrent recipient"));
            }
            long roomsBefore = jdbc.queryForObject("select count(*) from chat_rooms", Long.class);
            var ids = race(() -> create(senders.get(0), recipients.get(0)),
                    () -> create(senders.get(1), recipients.get(1)),
                    () -> create(senders.get(2), recipients.get(2)),
                    () -> create(senders.get(3), recipients.get(3)));
            for (int pair = 0; pair < 4; pair++) {
                var pending = recipients.get(pair).get("/api/requests/incoming");
                assertEquals(1, pending.size());
                assertEquals(ids.get(pair).longValue(), pending.get(0).get("id").asLong());
            }
            assertEquals(roomsBefore, jdbc.queryForObject("select count(*) from chat_rooms", Long.class));

            var accepted = race(() -> acceptPending(recipients.get(0), ids.get(0)),
                    () -> acceptPending(recipients.get(1), ids.get(1)),
                    () -> acceptPending(recipients.get(2), ids.get(2)),
                    () -> acceptPending(recipients.get(3), ids.get(3)));
            assertEquals(ids, accepted);
            for (int pair = 0; pair < 4; pair++) {
                var sender = senders.get(pair);
                var recipient = recipients.get(pair);
                var rooms = sender.get("/api/chat/rooms");
                assertEquals(1, rooms.size());
                long room = rooms.get(0).get("roomId").asLong();
                roomIds.add(room);
                assertEquals(recipient.id, rooms.get(0).get("otherUserId").asLong());
                assertEquals(2L, jdbc.queryForObject("select count(*) from chat_members where room_id=?", Long.class, room));
                assertEquals(1L, jdbc.queryForObject("""
                        select count(*) from match_requests
                        where from_user_id in (?,?) and to_user_id in (?,?) and status in ('PENDING','ACCEPTED')
                        """, Long.class, sender.id, recipient.id, sender.id, recipient.id));
                assertEquals("ACCEPTED", jdbc.queryForObject("select status from match_requests where id=?",
                        String.class, ids.get(pair)));
            }
            assertEquals(roomsBefore + 4, jdbc.queryForObject("select count(*) from chat_rooms", Long.class));
        }
    }

    @Test
    void retryStartsWithRolledBackMySqlStateAndRechecksEligibility() throws Exception {
        Client first = signup("Retry sender");
        Client second = signup("Retry recipient");
        for (Client client : List.of(first, second)) {
            client.call(200, "PUT", "/api/my/profile", Map.of("gender", "FEMALE"));
        }
        AppUser actor = users.findById(first.id).orElseThrow();
        var attempts = new AtomicInteger();
        var failure = assertThrows(IllegalArgumentException.class, () -> matchTransactions.run(() -> {
            if (attempts.incrementAndGet() == 1) {
                requests.create(actor, second.id, ConnectionPurpose.ROOMMATE);
                // Use the observed driver signal to test rollback deterministically against a real database.
                throw new CannotAcquireLockException("Controlled deadlock signal",
                        new SQLException("Controlled deadlock signal", "40001", 1213));
            }
            assertEquals(0L, jdbc.queryForObject("select count(*) from match_requests where from_user_id=?",
                    Long.class, first.id));
            jdbc.update("update profiles set gender='MALE' where user_id=?", second.id);
            return requests.create(actor, second.id, ConnectionPurpose.ROOMMATE);
        }));
        assertTrue(failure.getMessage().contains("same eligible gender"));
        assertEquals(2, attempts.get());
        assertEquals(0, first.get("/api/requests/outgoing").size());
        assertEquals(0, second.get("/api/chat/rooms").size());
        assertEquals("FEMALE", jdbc.queryForObject("select gender from profiles where user_id=?", String.class, second.id));
    }

    @Test
    void simultaneousDifferentPurposesLeaveOnePendingConnection() throws Exception {
        Client first = signup("Roommate Sender");
        Client second = signup("Friend Sender");
        for (Client client : List.of(first, second)) {
            client.call(200, "PUT", "/api/my/profile", Map.of("gender", "FEMALE"));
        }
        AppUser a = users.findById(first.id).orElseThrow();
        AppUser b = users.findById(second.id).orElseThrow();
        var created = race(() -> tryCreate(a, b, ConnectionPurpose.ROOMMATE),
                () -> tryCreate(b, a, ConnectionPurpose.SOCIAL));
        assertEquals(1, created.stream().filter(Boolean::booleanValue).count());
        var rows = jdbc.queryForList("SELECT purpose FROM match_requests WHERE from_user_id IN (?, ?) AND to_user_id IN (?, ?)",
                String.class, first.id, second.id, first.id, second.id);
        assertEquals(List.of(created.getFirst() ? "ROOMMATE" : "SOCIAL"), rows);
        assertEquals(0, first.get("/api/chat/rooms").size());
        assertEquals(0, second.get("/api/chat/rooms").size());
    }

    private boolean tryCreate(AppUser from, AppUser to, ConnectionPurpose purpose) {
        try {
            requests.create(from, to.getId(), purpose);
            return true;
        } catch (IllegalArgumentException conflict) {
            assertEquals("A different request is already pending for this connection", conflict.getMessage());
            return false;
        }
    }

    private void failSendAfterConcurrentChange(TransactionTemplate tx, AppUser sender, long room,
                                               Runnable change, Class<? extends RuntimeException> failure) throws Exception {
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var writer = workers.submit(() -> tx.executeWithoutResult(transaction -> {
                change.run();
                locked.countDown();
                await(release);
            }));
            try {
                await(locked);
                var send = workers.submit(() -> chat.sendText(sender, chat.getRoomOrThrow(room), "Concurrent message"));
                assertThrows(TimeoutException.class, () -> send.get(250, TimeUnit.MILLISECONDS));
                release.countDown();
                writer.get(5, TimeUnit.SECONDS);
                assertInstanceOf(failure,
                        assertThrows(ExecutionException.class, () -> send.get(5, TimeUnit.SECONDS)).getCause());
                assertEquals(0L, countMessages(room));
            } finally {
                release.countDown();
            }
        }
    }

    private long countMessages(long room) {
        return jdbc.queryForObject("select count(*) from messages where room_id=?", Long.class, room);
    }

    @SafeVarargs
    private static <T> List<T> race(Callable<T>... operations) throws Exception {
        var ready = new CountDownLatch(operations.length);
        var begin = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(operations.length)) {
            var results = new ArrayList<java.util.concurrent.Future<T>>();
            for (var operation : operations) {
                results.add(workers.submit(() -> { ready.countDown(); await(begin); return operation.call(); }));
            }
            await(ready);
            begin.countDown();
            var values = new ArrayList<T>();
            for (var result : results) values.add(result.get(10, TimeUnit.SECONDS));
            return values;
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(8, TimeUnit.SECONDS), "Concurrent operation did not reach its gate");
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new AssertionError(stopped);
        }
    }

    private static void exchange(Stomp sender, Stomp receiver, long user, long room, String message) throws Exception {
        sender.text(room, message);
        JsonNode delivered = receiver.message();
        assertEquals(message, delivered.get("content").asString());
        assertEquals(user, delivered.get("senderUserId").asLong());
        assertEquals(room, delivered.get("roomId").asLong());
        sender.message();
    }

    private long create(Client from, Client to) throws Exception {
        return from.call(200, "POST", "/api/requests/" + to.id, FRIEND_REQUEST).get("id").asLong();
    }

    private long acceptPending(Client recipient, long requestId) throws Exception {
        var request = recipient.call(200, "POST", "/api/requests/" + requestId + "/accept", null);
        assertEquals("ACCEPTED", request.get("status").asString());
        return request.get("id").asLong();
    }

    private long accept(Client from, Client to) throws Exception {
        long id = create(from, to);
        assertEquals(id, to.get("/api/requests/incoming").get(0).get("id").asLong());
        assertEquals(id, from.get("/api/requests/outgoing").get(0).get("id").asLong());
        to.call(200, "POST", "/api/requests/" + id + "/accept", null);
        long room = from.get("/api/chat/rooms").get(0).get("roomId").asLong();
        roomIds.add(room);
        return room;
    }

    private Client signup(String name) throws Exception {
        var client = new Client();
        String email = "b03-" + UUID.randomUUID() + "@example.invalid";
        client.call(200, "POST", "/api/auth/signup",
                Map.of("name", name, "email", email, "password", "Synthetic-b03-password-1"));
        client.id = client.get("/api/me").get("id").asLong();
        userIds.add(client.id);
        return client;
    }

    private String origin() { return "http://127.0.0.1:" + port; }
    private static String history(long room) { return "/api/chat/rooms/" + room + "/messages"; }
    private static String topic(long room) { return "/topic/rooms/" + room; }

    private static byte[] multipart(String boundary, byte[] image) throws IOException {
        var stream = new ByteArrayOutputStream();
        stream.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"test.png\"\r\n"
                + "Content-Type: image/png\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        stream.write(image);
        stream.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        return stream.toByteArray();
    }

    final class Client {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).connectTimeout(Duration.ofSeconds(4)).build();
        long id;

        JsonNode get(String path) throws Exception { return call(200, "GET", path, null); }

        JsonNode call(int status, String method, String path, Map<String, ?> data) throws Exception {
            var response = request(status, method, path, data == null ? null : "application/json",
                    data == null ? null : JSON.writeValueAsBytes(data));
            return response.body().length == 0 ? null : JSON.readTree(response.body());
        }

        HttpResponse<byte[]> request(int status, String method, String path, String contentType, byte[] data) throws Exception {
            var request = HttpRequest.newBuilder(URI.create(origin() + path)).timeout(Duration.ofSeconds(8));
            if (!method.equals("GET")) {
                var csrf = get("/api/csrf");
                request.header(csrf.get("headerName").asString(), csrf.get("token").asString());
            }
            if (contentType != null) request.header("Content-Type", contentType);
            var result = http.send(request.method(method, data == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(data)).build(), HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(status, result.statusCode(), method + " " + path);
            return result;
        }

        JsonNode upload(long room, byte[] image) throws Exception {
            String boundary = "synthetic-upload";
            return JSON.readTree(request(200, "POST", "/api/chat/rooms/" + room + "/image",
                    "multipart/form-data; boundary=" + boundary, multipart(boundary, image)).body());
        }

        Stomp connect(boolean sockJs) throws Exception {
            var listener = new Stomp(sockJs);
            String path = sockJs ? "/ws/001/" + UUID.randomUUID().toString().replace("-", "") + "/websocket" : "/ws/websocket";
            listener.socket = http.newWebSocketBuilder().header("Origin", origin())
                    .buildAsync(URI.create("ws://127.0.0.1:" + port + path), listener).get(5, TimeUnit.SECONDS);
            try {
                if (sockJs) assertEquals("o", listener.events.poll(5, TimeUnit.SECONDS));
                listener.send("CONNECT\naccept-version:1.2\nhost:localhost\nheart-beat:0,0\n\n\0");
                listener.await("CONNECTED");
                return listener;
            } catch (Exception | AssertionError failure) {
                listener.close();
                throw failure;
            }
        }
    }

    static final class Stomp implements WebSocket.Listener, AutoCloseable {
        final LinkedBlockingQueue<String> events = new LinkedBlockingQueue<>();
        final CompletableFuture<Integer> closed = new CompletableFuture<>();
        final StringBuilder fragments = new StringBuilder();
        final boolean sockJs;
        WebSocket socket;

        Stomp(boolean sockJs) { this.sockJs = sockJs; }

        @Override public void onOpen(WebSocket webSocket) { webSocket.request(1); }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            fragments.append(data);
            if (last) {
                var frame = fragments.toString();
                fragments.setLength(0);
                if (sockJs && frame.startsWith("a")) {
                    for (JsonNode element : JSON.readTree(frame.substring(1))) events.add(element.asString());
                } else {
                    events.add(frame);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override public void onError(WebSocket webSocket, Throwable failure) {
            closed.completeExceptionally(failure);
        }

        void send(String frame) throws Exception {
            socket.sendText(sockJs ? JSON.writeValueAsString(List.of(frame)) : frame, true).get(5, TimeUnit.SECONDS);
        }

        void subscribe(long room) throws Exception {
            send("SUBSCRIBE\nid:room-" + room + "\ndestination:" + topic(room) + "\n\n\0");
            // STOMP's simple broker has no receipt for SUBSCRIBE. Wait for the server to register the route.
            Thread.sleep(120);
        }

        void text(long room, String message) throws Exception {
            send("SEND\ndestination:/app/chat.send/" + room + "\ncontent-type:application/json\n\n"
                    + JSON.writeValueAsString(Map.of("content", message)) + "\0");
        }

        JsonNode message() throws Exception {
            String frame = await("MESSAGE");
            return JSON.readTree(frame.substring(frame.indexOf("\n\n") + 2, frame.indexOf('\0')));
        }

        String await(String command) throws Exception {
            String frame = events.poll(5, TimeUnit.SECONDS);
            assertNotNull(frame, "Expected STOMP " + command);
            assertTrue(frame.startsWith(command + "\n"), "Unexpected STOMP command while waiting for " + command);
            return frame;
        }

        @Override public void close() { if (socket != null) socket.abort(); }
    }
}

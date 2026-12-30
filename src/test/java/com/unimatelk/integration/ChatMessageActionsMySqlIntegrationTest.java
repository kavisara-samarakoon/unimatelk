package com.unimatelk.integration;

import com.jayway.jsonpath.JsonPath;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.service.ChatMessageTime;
import com.unimatelk.service.ChatRetentionSweep;
import com.unimatelk.support.UploadTestSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import com.unimatelk.api.ChatDtos;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.context.WebApplicationContext;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringBootTest
@ContextConfiguration(initializers = B02MySqlIntegrationTest.DisposableDatabaseGuard.class)
@TestPropertySource(properties = "spring.datasource.hikari.connection-init-sql=SET time_zone = '+00:00'")
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
class ChatMessageActionsMySqlIntegrationTest {
    private static final String HISTORY = "/api/chat/rooms/{roomId}/messages";
    private static final String MESSAGE = HISTORY + "/{messageId}";
    private static final String PASSWORD = "Synthetic-chat-actions-01!";
    @Autowired WebApplicationContext context;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired ChatRetentionSweep retention;
    @MockitoBean ChatMessageTime time;
    @MockitoSpyBean(name = "brokerMessagingTemplate") SimpMessagingTemplate broker;

    private MockMvc mvc;
    private final List<Long> usersCreated = new ArrayList<>();
    private final List<Long> roomsCreated = new ArrayList<>();

    @BeforeEach
    void setup() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
        when(time.now()).thenReturn(Instant.now());
    }

    @AfterEach
    void cleanup() {
        for (long room : roomsCreated) {
            jdbc.update("DELETE FROM chat_message_retention WHERE room_id=?", room);
            jdbc.update("DELETE FROM chat_rooms WHERE id=?", room);
        }
        for (long user : usersCreated) {
            jdbc.update("DELETE FROM user_notification WHERE recipient_id=? OR peer_id=?", user, user);
            jdbc.update("DELETE FROM user_public_ids WHERE user_id=?", user);
            jdbc.update("DELETE FROM users WHERE id=?", user);
        }
    }

    @Test
    void repliesToPeerSelfAndImagePersistAndUnauthorizedTargetsAreDenied() throws Exception {
        var isha = signup("Isha");
        var noah = signup("Noah");
        var kavya = signup("Kavya");
        long room = connect(isha, noah);
        long otherRoom = connect(isha, kavya);
        long original = send(isha, room, null);
        long peerReply = send(noah, room, original);
        send(isha, room, original);
        var image = image(noah, room, peerReply);
        assertEquals(peerReply, number(image, "$.replyToMessageId"));
        long imageId = number(image, "$.id");
        send(isha, room, imageId);

        mvc.perform(get(HISTORY, room).session(login(isha)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(5))
                .andExpect(jsonPath("$.items[0].quote.excerpt").value("Image attachment"))
                .andExpect(jsonPath("$.items[2].quote.senderName").value("Isha"))
                .andExpect(jsonPath("$.items[3].replyToMessageId").value(original))
                .andExpect(jsonPath("$.items[3].quote.excerpt").value("Synthetic chat body"));
        mvc.perform(get(MESSAGE, room, original).session(noah.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(original));
        mvc.perform(get(MESSAGE, room, original).session(kavya.session())).andExpect(status().isForbidden());
        mvc.perform(post(HISTORY, room).session(kavya.session()).with(csrf()).contentType(APPLICATION_JSON)
                        .content(payload(original))).andExpect(status().isForbidden());
        mvc.perform(post(HISTORY, otherRoom).session(isha.session()).with(csrf()).contentType(APPLICATION_JSON)
                        .content(payload(original))).andExpect(status().isConflict());
        mvc.perform(post(HISTORY, room).session(isha.session()).with(csrf()).contentType(APPLICATION_JSON)
                        .content(payload(Long.MAX_VALUE))).andExpect(status().isConflict());

        mvc.perform(post("/api/safety/block/{id}", isha.id()).session(noah.session()).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(delete(MESSAGE, room, original).session(isha.session()).with(csrf()).param("everyone", "true"))
                .andExpect(status().isForbidden());
        mvc.perform(get(MESSAGE, room, original).session(noah.session())).andExpect(status().isForbidden());
    }

    @Test
    void hidingAnImageChangesOnlyOneViewUnreadCountsPreviewsQuotesAndMediaAccess() throws Exception {
        var sender = signup("Isha");
        var peer = signup("Noah");
        long room = connect(sender, peer);
        var upload = image(sender, room, null);
        long original = number(upload, "$.id");
        String url = JsonPath.read(upload.getResponse().getContentAsString(), "$.attachmentUrl");
        long reply = send(sender, room, original);
        mvc.perform(get("/api/chat/rooms").session(peer.session())).andExpect(jsonPath("$[0].unreadCount").value(2));
        org.mockito.Mockito.clearInvocations(broker);
        assertEquals(204, remove(peer, room, original, false));
        org.mockito.Mockito.verify(broker).convertAndSend("/topic/chat-inbox/" + peer.id(),
                new ChatDtos.InboxSignal("INBOX_CHANGED", null, null));
        org.mockito.Mockito.verify(broker, org.mockito.Mockito.never()).convertAndSend(
                org.mockito.ArgumentMatchers.eq("/topic/chat-inbox/" + sender.id()), org.mockito.ArgumentMatchers.any(Object.class));
        org.mockito.Mockito.verify(broker, org.mockito.Mockito.never()).convertAndSend(
                org.mockito.ArgumentMatchers.eq("/topic/rooms/" + room), org.mockito.ArgumentMatchers.any(Object.class));
        assertEquals(409, remove(peer, room, original, false));
        mvc.perform(get(HISTORY, room).session(login(peer)).param("afterId", "0"))
                .andExpect(jsonPath("$.total").value(1)).andExpect(jsonPath("$.items[0].id").value(reply))
                .andExpect(jsonPath("$.items[0].quote").doesNotExist());
        mvc.perform(get("/api/chat/rooms").session(peer.session())).andExpect(jsonPath("$[0].unreadCount").value(1));
        mvc.perform(get("/api/chat/rooms").session(sender.session()))
                .andExpect(jsonPath("$[0].messageRevision").value(0));
        mvc.perform(get(url).session(peer.session())).andExpect(status().isNotFound());
        mvc.perform(get(url).session(sender.session())).andExpect(status().isOk());
        mvc.perform(get(HISTORY, room).session(sender.session())).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].quote.excerpt").value("Image attachment"));
        assertEquals(204, remove(peer, room, reply, false));
        mvc.perform(get("/api/chat/rooms").session(peer.session()))
                .andExpect(jsonPath("$[0].unreadCount").value(0)).andExpect(jsonPath("$[0].lastMessage").doesNotExist());
        assertEquals(204, remove(sender, room, original, false));
        assertEquals(1, countRetention(original));
        mvc.perform(get(url).session(sender.session())).andExpect(status().isNotFound());
    }

    @Test
    void senderOnlyDeadlineIsExclusiveUsingServerTimestampAndDeletedQuotesAreRedacted() throws Exception {
        var sender = signup("Isha");
        var peer = signup("Noah");
        var outsider = signup("Kavya");
        long room = connect(sender, peer);
        long before = send(sender, room, null);
        long at = send(sender, room, null);
        long after = send(sender, room, null);
        long reply = send(peer, room, before);
        assertEquals(403, remove(peer, room, before, true));
        assertEquals(403, remove(outsider, room, before, true));
        mvc.perform(delete(MESSAGE, room, before).param("everyone", "true").session(sender.session()))
                .andExpect(status().isForbidden());

        Instant boundary = boundaryFor(before);
        when(time.now()).thenReturn(boundary.minusMillis(1));
        assertEquals(204, remove(sender, room, before, true));
        assertEquals(409, remove(sender, room, before, true));
        when(time.now()).thenReturn(boundaryFor(at));
        assertEquals(409, remove(sender, room, at, true));
        when(time.now()).thenReturn(boundaryFor(after).plusMillis(1));
        assertEquals(409, remove(sender, room, after, true));

        for (var viewer : List.of(sender, peer)) {
            mvc.perform(get(HISTORY, room).session(login(viewer))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[0].id").value(reply))
                    .andExpect(jsonPath("$.items[0].quote").doesNotExist())
                    .andExpect(jsonPath("$.items[3].type").value("DELETED"))
                    .andExpect(jsonPath("$.items[3].content").doesNotExist())
                    .andExpect(jsonPath("$.items[3].attachmentUrl").doesNotExist());
            mvc.perform(get(MESSAGE, room, before).session(viewer.session())).andExpect(status().isNotFound());
        }
        assertEquals(1, countRetention(before));
        assertEquals(0, countRetention(at));
        mvc.perform(post(HISTORY, room).session(peer.session()).with(csrf()).contentType(APPLICATION_JSON)
                        .content(payload(before))).andExpect(status().isConflict());
    }

    @Test
    void competingDeletesHaveOneWinnerAndAnOverlappingReplyNeverPreservesAnOriginalQuote() throws Exception {
        var sender = signup("Isha");
        var peer = signup("Noah");
        long room = connect(sender, peer);
        long message = send(sender, room, null);
        when(time.now()).thenReturn(Instant.now());
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var first = pool.submit(() -> { start.await(); return remove(sender, room, message, true); });
            var second = pool.submit(() -> { start.await(); return remove(sender, room, message, true); });
            var reply = pool.submit(() -> {
                start.await();
                return mvc.perform(post(HISTORY, room).session(peer.session()).with(csrf())
                        .contentType(APPLICATION_JSON).content(payload(message))).andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertEquals(List.of(204, 409), List.of(first.get(8, TimeUnit.SECONDS), second.get(8, TimeUnit.SECONDS))
                    .stream().sorted().toList());
            int replyStatus = reply.get(8, TimeUnit.SECONDS);
            assertTrue(replyStatus == 201 || replyStatus == 409);
            if (replyStatus == 201) {
                mvc.perform(get(HISTORY, room).session(peer.session()))
                        .andExpect(jsonPath("$.items[0].quote").doesNotExist());
            }
        }
        assertEquals(1, countRetention(message));
    }

    @Test
    void attachmentsStayPrivateUntilSixtyDayPurgeAndRetryIsSafe() throws Exception {
        var sender = signup("Isha");
        var peer = signup("Noah");
        long room = connect(sender, peer);
        var upload = image(sender, room, null);
        long message = number(upload, "$.id");
        String url = JsonPath.read(upload.getResponse().getContentAsString(), "$.attachmentUrl");
        Path path = attachmentPath(url);
        Instant deletionTime = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        when(time.now()).thenReturn(deletionTime);
        assertEquals(204, remove(sender, room, message, true));
        mvc.perform(get(url).session(sender.session())).andExpect(status().isNotFound());
        mvc.perform(get(url).session(peer.session())).andExpect(status().isNotFound());
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        when(time.now()).thenReturn(deletionTime.plus(Duration.ofDays(60)).minusMillis(1));
        retention.sweep();
        assertTrue(Files.isRegularFile(path));
        assertEquals(1, countRetention(message));
        when(time.now()).thenReturn(deletionTime.plus(Duration.ofDays(60)));
        retention.sweep();
        retention.sweep();
        assertFalse(Files.exists(path));
        assertEquals(0, countRetention(message));
        mvc.perform(get(HISTORY, room).session(peer.session())).andExpect(jsonPath("$.items[0].type").value("DELETED"));
    }

    @Test
    void purgeRetainsAFileThatStillHasAVisibleReference() throws Exception {
        var sender = signup("Isha");
        var peer = signup("Noah");
        long room = connect(sender, peer);
        var upload = image(sender, room, null);
        long removed = number(upload, "$.id");
        long stillVisible = number(image(sender, room, null), "$.id");
        String url = JsonPath.read(upload.getResponse().getContentAsString(), "$.attachmentUrl");
        jdbc.update("update messages set attachment_url=? where id=?", url, stillVisible);
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        when(time.now()).thenReturn(now);
        assertEquals(204, remove(sender, room, removed, true));
        when(time.now()).thenReturn(now.plus(Duration.ofDays(60)));
        retention.sweep();
        assertEquals(0, countRetention(removed));
        assertTrue(Files.isRegularFile(attachmentPath(url)));
        mvc.perform(get(url).session(peer.session())).andExpect(status().isOk());
    }

    @Test
    void blockedFilesystemPurgeLeavesARetryObligationButErasesExpiredText() throws Exception {
        var sender = signup("Isha");
        var peer = signup("Noah");
        long room = connect(sender, peer);
        var upload = image(sender, room, null);
        long message = number(upload, "$.id");
        String url = JsonPath.read(upload.getResponse().getContentAsString(), "$.attachmentUrl");
        Path livePath = attachmentPath(url);
        Path heldPath = livePath.resolveSibling(livePath.getFileName() + ".test-hold");
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        when(time.now()).thenReturn(now);
        assertEquals(204, remove(sender, room, message, true));
        jdbc.update("update chat_message_retention set original_content='Synthetic retained text' where message_id=?", message);

        Files.move(livePath, heldPath);
        try {
            Files.createDirectory(livePath);
            when(time.now()).thenReturn(now.plus(Duration.ofDays(60)));
            retention.sweep();
            assertTrue(Files.isDirectory(livePath));
            assertEquals(1, countRetention(message));
            assertEquals(0, jdbc.queryForObject("""
                    select count(*) from chat_message_retention where message_id=? and original_content is not null
                    """, Integer.class, message));
        } finally {
            Files.deleteIfExists(livePath);
            Files.move(heldPath, livePath);
        }
        when(time.now()).thenReturn(now.plus(Duration.ofDays(60)).plusSeconds(60));
        retention.sweep();
        assertEquals(0, countRetention(message));
        assertFalse(Files.exists(livePath));
    }

    private Path attachmentPath(String url) {
        return Path.of(context.getEnvironment().getRequiredProperty("app.uploads-dir"))
                .resolve(url.substring("/uploads/".length()));
    }

    private record Account(long id, String email, MockHttpSession session) {}

    private Account signup(String name) throws Exception {
        String email = "chat-p04-" + System.nanoTime() + "@example.invalid";
        var result = mvc.perform(post("/api/auth/signup").with(csrf()).contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","name":"%s"}
                                """.formatted(email, PASSWORD, name))).andExpect(status().isOk()).andReturn();
        long id = users.findByEmail(email).orElseThrow().getId();
        usersCreated.add(id);
        return new Account(id, email, (MockHttpSession) result.getRequest().getSession(false));
    }

    private MockHttpSession login(Account account) throws Exception {
        return (MockHttpSession) mvc.perform(post("/api/auth/login").with(csrf()).contentType(APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(account.email(), PASSWORD))).andExpect(status().isOk())
                .andReturn().getRequest().getSession(false);
    }

    private long connect(Account sender, Account receiver) throws Exception {
        var request = mvc.perform(post("/api/requests/{id}", receiver.id()).with(csrf()).session(sender.session())
                        .contentType(APPLICATION_JSON).content("{\"purpose\":\"SOCIAL\"}"))
                .andExpect(status().isOk()).andReturn();
        mvc.perform(post("/api/requests/{id}/accept", number(request, "$.id"))
                        .with(csrf()).session(receiver.session())).andExpect(status().isOk());
        var result = mvc.perform(get("/api/chat/rooms").session(sender.session())).andReturn();
        List<Number> matching = JsonPath.read(result.getResponse().getContentAsString(),
                "$[?(@.otherUserId == " + receiver.id() + ")].roomId");
        long room = matching.getFirst().longValue();
        roomsCreated.add(room);
        return room;
    }

    private static String payload(Long quote) {
        return "{\"content\":\"Synthetic chat body\",\"replyToMessageId\":" + quote + "}";
    }

    private long send(Account actor, long room, Long quote) throws Exception {
        var result = mvc.perform(post(HISTORY, room).session(actor.session()).with(csrf()).contentType(APPLICATION_JSON)
                        .content(payload(quote))).andExpect(status().isCreated()).andReturn();
        return number(result, "$.id");
    }

    private MvcResult image(Account actor, long room, Long quote) throws Exception {
        var request = multipart("/api/chat/rooms/{roomId}/image", room)
                .file(new MockMultipartFile("file", "synthetic.png", "image/png", UploadTestSupport.image("png")))
                .session(actor.session()).with(csrf());
        if (quote != null) request.param("replyToMessageId", quote.toString());
        return mvc.perform(request).andExpect(status().isOk()).andReturn();
    }

    private int remove(Account actor, long room, long message, boolean everyone) throws Exception {
        return mvc.perform(delete(MESSAGE, room, message).with(csrf()).session(actor.session())
                        .param("everyone", Boolean.toString(everyone))).andReturn().getResponse().getStatus();
    }

    private int countRetention(long message) {
        return jdbc.queryForObject("select count(*) from chat_message_retention where message_id=?", Integer.class, message);
    }

    private Instant boundaryFor(long message) {
        long epoch = jdbc.queryForObject("select unix_timestamp(created_at) from messages where id=?", Long.class, message);
        return Instant.ofEpochSecond(epoch).plus(Duration.ofMinutes(15));
    }

    private static long number(MvcResult result, String path) throws Exception {
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), path)).longValue();
    }
}

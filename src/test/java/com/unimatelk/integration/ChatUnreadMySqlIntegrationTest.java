package com.unimatelk.integration;

import com.jayway.jsonpath.JsonPath;
import com.unimatelk.domain.Message;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.service.ChatService;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
class ChatUnreadMySqlIntegrationTest {
    private static final String PASSWORD = "Synthetic-unread-fixture-1";
    @Autowired WebApplicationContext context;
    @Autowired ChatService chat;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transaction;

    private MockMvc mvc;
    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> roomIds = new ArrayList<>();

    @BeforeEach
    void setup() { mvc = webAppContextSetup(context).apply(springSecurity()).build(); }

    @AfterEach
    void cleanup() {
        roomIds.forEach(id -> jdbc.update("DELETE FROM chat_rooms WHERE id=?", id));
        userIds.forEach(id -> jdbc.update("DELETE FROM user_notification WHERE recipient_id=? OR peer_id=?", id, id));
        userIds.forEach(id -> jdbc.update("DELETE FROM user_public_ids WHERE user_id=?", id));
        userIds.forEach(id -> jdbc.update("DELETE FROM users WHERE id=?", id));
    }

    @Test
    void roomCardsUseBothCurrentUploadedPortraitsWithoutChangingMediaAccess() throws Exception {
        Participant isha = signup(), noah = signup(), kavya = signup();
        long room = connect(isha, noah);
        String rooms = "/api/chat/rooms";

        mvc.perform(get(rooms).session(noah.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].otherUserId").value(isha.id()))
                .andExpect(jsonPath("$[0].otherPicture").doesNotExist());
        String ishaPortrait = uploadPortrait(isha, "png", "image/png");
        String noahPortrait = uploadPortrait(noah, "jpeg", "image/jpeg");
        // Google/legacy account data can differ from the currently uploaded portrait.
        String providerPicture = "https://example.invalid/stale-provider-picture.png";
        jdbc.update("UPDATE users SET picture_url=? WHERE id=?", providerPicture, isha.id());
        mvc.perform(get("/api/me").session(isha.session())).andExpect(jsonPath("$.picture").value(providerPicture));
        mvc.perform(get(rooms).session(noah.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].otherUserId").value(isha.id()))
                .andExpect(jsonPath("$[0].otherPicture").value(ishaPortrait));
        mvc.perform(get(rooms).session(isha.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].otherUserId").value(noah.id()))
                .andExpect(jsonPath("$[0].otherPicture").value(noahPortrait));
        mvc.perform(get(rooms).session(kavya.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
        mvc.perform(get(ishaPortrait)).andExpect(status().isUnauthorized());
        mvc.perform(get(ishaPortrait).session(noah.session())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));

        String replacement = uploadPortrait(isha, "png", "image/png");
        assertNotEquals(ishaPortrait, replacement);
        mvc.perform(get(rooms).session(noah.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].otherPicture").value(replacement));
        mvc.perform(get(rooms).session(signIn(noah.email()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].otherPicture").value(replacement));
        mvc.perform(get(ishaPortrait).session(noah.session())).andExpect(status().isNotFound());
        long message = send(isha, room, "History stays available").getId();
        mvc.perform(get("/api/chat/rooms/{room}/messages", room).session(noah.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(message));

        mvc.perform(post("/api/safety/block/{id}", isha.id()).with(csrf()).session(noah.session()))
                .andExpect(status().isOk());
        for (Participant viewer : List.of(isha, noah)) {
            mvc.perform(get(rooms).session(viewer.session())).andExpect(status().isOk())
                    .andExpect(jsonPath("$").isEmpty());
            mvc.perform(get("/api/chat/rooms/{room}/messages", room).session(viewer.session()))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(get(replacement).session(noah.session())).andExpect(status().isNotFound());
        mvc.perform(get(noahPortrait).session(isha.session())).andExpect(status().isNotFound());
    }

    @Test
    void conversationMutePersistsIndependentlyWithoutChangingDeliveryUnreadOrConnections() throws Exception {
        Participant isha = signup(), noah = signup(), kavya = signup();
        long room = connect(isha, noah);
        long otherRoom = connect(isha, kavya);
        String endpoint = "/api/chat/rooms/{room}/mute";
        assertFalse(muted(isha.session(), room));
        assertFalse(muted(noah.session(), room));
        mvc.perform(put(endpoint, room).session(isha.session()).contentType(APPLICATION_JSON)
                .content("{\"muted\":true}")).andExpect(status().isForbidden());
        mvc.perform(put(endpoint, room).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"muted\":true}")).andExpect(status().isUnauthorized());
        mvc.perform(put(endpoint, room).session(isha.session()).with(csrf()).contentType(APPLICATION_JSON)
                .content("{}")).andExpect(status().isBadRequest());
        assertEquals(403, updateMute(kavya.session(), room, true));
        assertEquals(403, updateMute(isha.session(), Long.MAX_VALUE, true));

        assertEquals(204, updateMute(isha.session(), room, true));
        assertEquals(204, updateMute(isha.session(), room, true));
        MockHttpSession anotherSession = signIn(isha.email());
        assertTrue(muted(anotherSession, room));
        assertFalse(muted(anotherSession, otherRoom));
        assertFalse(muted(noah.session(), room));

        assertEquals(204, updateMute(noah.session(), room, true));
        var incoming = send(noah, room, "Still delivered while muted");
        assertEquals(List.of(incoming.getId()), unreadIds(anotherSession, room));
        mvc.perform(get("/api/chat/rooms/{room}/messages", room).session(anotherSession))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].content").value(incoming.getContent()));
        assertEquals(204, ack(anotherSession, room, "[%d]".formatted(incoming.getId())));
        assertEquals(0, unread(signIn(isha.email()), room));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM match_requests WHERE status='ACCEPTED' "
                + "AND from_user_id=? AND to_user_id IN (?,?)", Integer.class, isha.id(), noah.id(), kavya.id()));

        mvc.perform(post("/api/safety/block/{id}", noah.id()).with(csrf()).session(isha.session()))
                .andExpect(status().isOk());
        assertEquals(403, updateMute(isha.session(), room, false));
        assertEquals(403, updateMute(noah.session(), room, false));
        mvc.perform(delete("/api/safety/block/{id}", noah.id()).with(csrf()).session(isha.session()))
                .andExpect(status().isOk());
        assertTrue(muted(anotherSession, room));
        jdbc.update("UPDATE users SET status='TEMP_BLOCKED' WHERE id=?", noah.id());
        assertEquals(403, updateMute(isha.session(), room, false));
        jdbc.update("UPDATE users SET status='ACTIVE' WHERE id=?", noah.id());
        assertEquals(204, updateMute(anotherSession, room, false));
        assertFalse(muted(isha.session(), room));
        assertTrue(muted(noah.session(), room));
        jdbc.update("UPDATE chat_rooms SET archived_at = UTC_TIMESTAMP(3) WHERE id=?", room);
        assertEquals(403, updateMute(isha.session(), room, true));
        assertEquals(403, updateMute(noah.session(), room, false));
    }

    private int updateMute(MockHttpSession session, long room, boolean muted) throws Exception {
        return mvc.perform(put("/api/chat/rooms/{room}/mute", room).session(session).with(csrf())
                .contentType(APPLICATION_JSON).content("{\"muted\":%s}".formatted(muted)))
                .andReturn().getResponse().getStatus();
    }

    private boolean muted(MockHttpSession session, long room) throws Exception {
        var result = mvc.perform(get("/api/chat/rooms").session(session))
                .andExpect(status().isOk()).andReturn();
        List<Boolean> values = JsonPath.read(result.getResponse().getContentAsString(),
                "$[?(@.roomId == %d)].muted".formatted(room));
        return values.getFirst();
    }

    private String uploadPortrait(Participant owner, String format, String mime) throws Exception {
        var file = new MockMultipartFile("file", "synthetic." + format, mime, UploadTestSupport.image(format));
        var response = mvc.perform(multipart("/api/profile/me/profile-photo").file(file).session(owner.session()).with(csrf()))
                .andExpect(status().isOk()).andReturn();
        return JsonPath.read(response.getResponse().getContentAsString(), "$.url");
    }

    @Test
    void textResponseIdentifiesCommittedMessagesAndPreservesAuthorizationAndUnread() throws Exception {
        Participant sender = signup(), peer = signup(), outsider = signup();
        long room = connect(sender, peer);
        String endpoint = "/api/chat/rooms/{room}/messages";
        String text = "{\"content\":\"Same deliberate text\"}";
        mvc.perform(post(endpoint, room).session(sender.session()).contentType(APPLICATION_JSON).content(text))
                .andExpect(status().isForbidden());
        mvc.perform(post(endpoint, room).with(csrf()).contentType(APPLICATION_JSON).content(text))
                .andExpect(status().isUnauthorized());
        mvc.perform(post(endpoint, room).with(csrf()).session(outsider.session()).contentType(APPLICATION_JSON).content(text))
                .andExpect(status().isForbidden());
        mvc.perform(post(endpoint, room).with(csrf()).session(sender.session()).contentType(APPLICATION_JSON)
                        .content("{\"content\":\"   \"}"))
                .andExpect(status().isBadRequest());
        assertEquals(List.of(), jdbc.queryForList("SELECT id FROM messages WHERE room_id=?", Long.class, room));

        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            MvcResult response = mvc.perform(post(endpoint, room).with(csrf()).session(sender.session())
                            .contentType(APPLICATION_JSON).content(text))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.roomId").value(room))
                    .andExpect(jsonPath("$.senderUserId").value(sender.id()))
                    .andExpect(jsonPath("$.type").value("TEXT"))
                    .andExpect(jsonPath("$.content").value("Same deliberate text"))
                    .andReturn();
            ids.add(((Number) JsonPath.read(response.getResponse().getContentAsString(), "$.id")).longValue());
        }
        assertNotEquals(ids.getFirst(), ids.getLast());
        assertEquals(ids, jdbc.queryForList("SELECT id FROM messages WHERE room_id=? ORDER BY id", Long.class, room));
        mvc.perform(get(endpoint, room).session(peer.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.items[0].id").value(ids.getLast()))
                .andExpect(jsonPath("$.items[1].id").value(ids.getFirst()));
        assertEquals(0, unread(sender.session(), room));
        assertEquals(2, unread(peer.session(), room));
        jdbc.update("UPDATE messages SET created_at = '2026-12-10 10:15:58' WHERE room_id = ?", room);
        assertEquals(ids.reversed(), unreadIds(peer.session(), room));
        assertEquals(List.of(), unreadIds(sender.session(), room));
        assertEquals(List.of(), unreadIds(outsider.session(), room));

        mvc.perform(post("/api/safety/block/{id}", peer.id()).with(csrf()).session(sender.session()))
                .andExpect(status().isOk());
        mvc.perform(post(endpoint, room).with(csrf()).session(sender.session()).contentType(APPLICATION_JSON).content(text))
                .andExpect(status().isForbidden());
        assertEquals(ids, jdbc.queryForList("SELECT id FROM messages WHERE room_id=? ORDER BY id", Long.class, room));
    }

    @Test
    void recoveryWindowKeepsChronologicalPagesStableAndCountsOnlyThisRoomsGap() throws Exception {
        Participant viewer = signup(), peer = signup(), outsider = signup();
        long room = connect(viewer, peer), otherRoom = connect(peer, outsider);
        String endpoint = "/api/chat/rooms/{room}/messages";
        mvc.perform(get(endpoint, room).param("afterId", "0").session(viewer.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.throughId").value(0))
                .andExpect(jsonPath("$.newerCount").value(0)).andExpect(jsonPath("$.items").isEmpty());
        long known = send(peer, room, "Known future row").getId();
        jdbc.update("UPDATE messages SET created_at = '2036-01-01 00:00:00' WHERE id = ?", known);
        mvc.perform(get(endpoint, room).param("afterId", "0").session(viewer.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.throughId").value(known))
                .andExpect(jsonPath("$.newerCount").value(1));

        long first = send(peer, room, "First gap row").getId();
        long foreign = send(outsider, otherRoom, "Unrelated sequence ID").getId();
        long second = send(peer, room, "Second gap row").getId();
        assertTrue(first < foreign && foreign < second);
        jdbc.update("UPDATE messages SET created_at = '2026-12-10 10:15:58' WHERE id IN (?, ?)", first, second);
        mvc.perform(get(endpoint, room).param("afterId", Long.toString(known)).param("size", "2").session(viewer.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.throughId").value(second))
                .andExpect(jsonPath("$.newerCount").value(2)).andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items[0].id").value(known))
                .andExpect(jsonPath("$.items[1].id").value(second));

        long late = send(peer, room, "Committed after the snapshot").getId();
        mvc.perform(get(endpoint, room).param("afterId", Long.toString(known)).param("throughId", Long.toString(second))
                        .param("page", "1").param("size", "2").session(viewer.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.throughId").value(second))
                .andExpect(jsonPath("$.newerCount").value(2)).andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].id").value(first));
        mvc.perform(get(endpoint, room).session(viewer.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.throughId").doesNotExist())
                .andExpect(jsonPath("$.newerCount").doesNotExist()).andExpect(jsonPath("$.total").value(4))
                .andExpect(jsonPath("$.items[1].id").value(late));
        mvc.perform(get(endpoint, room).param("afterId", "0").session(outsider.session()))
                .andExpect(status().isForbidden());
        mvc.perform(get(endpoint, room).param("afterId", "0")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/safety/block/{id}", peer.id()).with(csrf()).session(viewer.session()))
                .andExpect(status().isOk());
        mvc.perform(get(endpoint, room).param("afterId", "0").session(viewer.session()))
                .andExpect(status().isForbidden());
    }

    @Test
    void exactReadsPersistIndependentlyAndRejectUnauthorizedBatchesAtomically() throws Exception {
        Participant alice = signup(), bob = signup(), carol = signup();
        MockHttpSession secondAliceSession = signIn(alice.email());
        long room = connect(alice, bob), otherRoom = connect(alice, carol);
        assertEquals(0, unread(alice.session(), room));

        long earlier = send(bob, room, "Earlier").getId();
        long later = send(bob, room, "Later").getId();
        long aliceMessage = send(alice, room, "Outgoing").getId();
        long foreignMessage = send(carol, otherRoom, "Other room").getId();
        assertEquals(2, unread(secondAliceSession, room));
        assertEquals(1, unread(alice.session(), otherRoom));
        assertEquals(1, unread(bob.session(), room));
        mvc.perform(get("/api/chat/rooms/{room}/messages", room).param("size", "1").session(alice.session()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(3));
        assertEquals(2, unread(alice.session(), room));

        assertEquals(400, ack(alice.session(), room, "[%d,%d]".formatted(later, foreignMessage)));
        assertEquals(400, ack(alice.session(), room, "[%d]".formatted(aliceMessage)));
        assertEquals(400, ack(alice.session(), room, "[9223372036854775807]"));
        assertEquals(403, ack(carol.session(), room, "[%d]".formatted(later)));
        mvc.perform(post("/api/chat/rooms/{room}/read", room).session(alice.session())
                .contentType(APPLICATION_JSON).content("{\"messageIds\":[%d]}".formatted(later)))
                .andExpect(status().isForbidden());
        assertEquals(2, unread(alice.session(), room));

        assertEquals(204, ack(secondAliceSession, room, "[%d,%d]".formatted(later, later)));
        assertEquals(1, unread(alice.session(), room));
        assertEquals(List.of(earlier), unreadIds(alice.session(), room));
        assertEquals(204, ack(alice.session(), room, "[%d]".formatted(earlier)));
        assertEquals(204, ack(secondAliceSession, room, "[%d]".formatted(later)));
        assertEquals(0, unread(signIn(alice.email()), room));
        assertEquals(1, unread(bob.session(), room));
        assertEquals(1, unread(alice.session(), otherRoom));

        long pending = send(bob, room, "Unavailable without clearing").getId();
        mvc.perform(post("/api/safety/block/{id}", bob.id()).with(csrf()).session(alice.session()))
                .andExpect(status().isOk());
        assertEquals(403, ack(alice.session(), room, "[%d]".formatted(pending)));
        mvc.perform(delete("/api/safety/block/{id}", bob.id()).with(csrf()).session(alice.session()))
                .andExpect(status().isOk());
        assertEquals(1, unread(alice.session(), room));
        jdbc.update("UPDATE users SET status='TEMP_BLOCKED' WHERE id=?", alice.id());
        assertEquals(403, ack(alice.session(), room, "[%d]".formatted(pending)));
        jdbc.update("UPDATE users SET status='ACTIVE' WHERE id=?", alice.id());
        assertEquals(1, unread(alice.session(), room));
    }

    @Test
    void acknowledgementsWaitingOnPersistingSendsOnlyClearTheirExplicitIds() throws Exception {
        Participant alice = signup(), bob = signup();
        MockHttpSession secondAliceSession = signIn(alice.email());
        long room = connect(alice, bob);
        long earlier = send(bob, room, "First visible message").getId();
        long later = send(bob, room, "Second visible message").getId();
        long outgoing = send(alice, room, "Visible to the peer").getId();
        var sendInserted = new CountDownLatch(1);
        var releaseSend = new CountDownLatch(1);
        var operationsStarted = new CountDownLatch(4);

        try (var workers = Executors.newFixedThreadPool(5)) {
            var holding = workers.submit(() -> transaction.executeWithoutResult(status -> {
                send(bob, room, "New message held before commit");
                sendInserted.countDown();
                await(releaseSend);
            }));
            try {
                assertTrue(sendInserted.await(5, TimeUnit.SECONDS));
                assertEquals(List.of(later, earlier), unreadIds(alice.session(), room));
                var first = workers.submit(() -> {
                    operationsStarted.countDown();
                    return ack(alice.session(), room, "[%d,%d]".formatted(earlier, later));
                });
                var second = workers.submit(() -> {
                    operationsStarted.countDown();
                    return ack(secondAliceSession, room, "[%d]".formatted(later));
                });
                var peer = workers.submit(() -> {
                    operationsStarted.countDown();
                    return ack(bob.session(), room, "[%d]".formatted(outgoing));
                });
                var concurrentSend = workers.submit(() -> {
                    operationsStarted.countDown();
                    return send(bob, room, "Concurrent message").getId();
                });
                assertTrue(operationsStarted.await(5, TimeUnit.SECONDS));
                assertThrows(TimeoutException.class, () -> first.get(250, TimeUnit.MILLISECONDS));
                releaseSend.countDown();
                holding.get(8, TimeUnit.SECONDS);
                assertEquals(204, first.get(8, TimeUnit.SECONDS));
                assertEquals(204, second.get(8, TimeUnit.SECONDS));
                assertEquals(204, peer.get(8, TimeUnit.SECONDS));
                assertTrue(concurrentSend.get(8, TimeUnit.SECONDS) > 0);
            } finally {
                releaseSend.countDown();
            }
        }
        assertEquals(2, unread(alice.session(), room));
        assertEquals(jdbc.queryForList("""
                SELECT id FROM messages WHERE room_id = ? AND id NOT IN (?, ?, ?) ORDER BY id DESC
                """, Long.class, room, earlier, later, outgoing), unreadIds(alice.session(), room));
        assertEquals(0, unread(bob.session(), room));
    }

    @Test
    void unreadIdentityWindowIsBoundedWithoutTruncatingTheCount() throws Exception {
        Participant alice = signup(), bob = signup();
        long room = connect(alice, bob);
        var ids = new ArrayList<Long>();
        for (int i = 0; i < 33; i++) ids.add(send(bob, room, "Unread " + i).getId());
        var rooms = mvc.perform(get("/api/chat/rooms").session(alice.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].unreadCount").value(33))
                .andReturn();
        assertEquals(ids.reversed().subList(0, 32), unreadIds(rooms, room));
    }

    private Participant signup() throws Exception {
        String email = "unread-" + System.nanoTime() + "@example.invalid";
        var result = mvc.perform(post("/api/auth/signup").with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\",\"name\":\"Unread QA\"}".formatted(email, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        long id = users.findByEmail(email).orElseThrow().getId();
        userIds.add(id);
        return new Participant(id, email, (MockHttpSession) result.getRequest().getSession(false));
    }

    private MockHttpSession signIn(String email) throws Exception {
        var result = mvc.perform(post("/api/auth/login").with(csrf()).contentType(APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return (MockHttpSession) result.getRequest().getSession(false);
    }

    private long connect(Participant caller, Participant peer) throws Exception {
        var request = mvc.perform(post("/api/requests/{id}", peer.id()).with(csrf()).session(caller.session())
                        .contentType(APPLICATION_JSON).content("{\"purpose\":\"SOCIAL\"}"))
                .andExpect(status().isOk()).andReturn();
        mvc.perform(post("/api/requests/{id}/accept", value(request, "$.id")).with(csrf()).session(peer.session()))
                .andExpect(status().isOk());
        var rooms = mvc.perform(get("/api/chat/rooms").session(caller.session())).andExpect(status().isOk()).andReturn();
        long room = value(rooms, "$[?(@.otherUserId == %d)].roomId".formatted(peer.id()));
        roomIds.add(room);
        return room;
    }

    private Message send(Participant sender, long room, String text) {
        return chat.sendText(users.findById(sender.id()).orElseThrow(), chat.getRoomOrThrow(room), text);
    }

    private int ack(MockHttpSession session, long room, String ids) throws Exception {
        return mvc.perform(post("/api/chat/rooms/{room}/read", room).with(csrf()).session(session)
                        .contentType(APPLICATION_JSON).content("{\"messageIds\":" + ids + "}"))
                .andReturn().getResponse().getStatus();
    }

    private long unread(MockHttpSession session, long room) throws Exception {
        var result = mvc.perform(get("/api/chat/rooms").session(session)).andExpect(status().isOk()).andReturn();
        return value(result, "$[?(@.roomId == %d)].unreadCount".formatted(room));
    }

    private List<Long> unreadIds(MockHttpSession session, long room) throws Exception {
        return unreadIds(mvc.perform(get("/api/chat/rooms").session(session))
                .andExpect(status().isOk()).andReturn(), room);
    }

    private static List<Long> unreadIds(MvcResult result, long room) throws Exception {
        List<List<Number>> ids = JsonPath.read(result.getResponse().getContentAsString(),
                "$[?(@.roomId == %d)].recentUnreadMessageIds".formatted(room));
        return ids.isEmpty() ? List.of() : ids.getFirst().stream().map(Number::longValue).toList();
    }

    private static long value(MvcResult result, String path) throws Exception {
        Object value = JsonPath.read(result.getResponse().getContentAsString(), path);
        if (value instanceof List<?> values) value = values.getFirst();
        return ((Number) value).longValue();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(8, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private record Participant(long id, String email, MockHttpSession session) {}
}

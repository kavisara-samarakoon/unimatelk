package com.unimatelk.config;

import com.unimatelk.identity.IdentityRollout;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.service.ChatService;
import com.unimatelk.service.CurrentUserService;
import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompDecoder;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.sockjs.frame.JacksonJsonSockJsMessageCodec;
import org.springframework.web.socket.sockjs.frame.SockJsFrame;
import org.springframework.web.socket.sockjs.frame.SockJsFrameType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

@Component
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
final class ChatDeliveryFence {
    static final int CACHE_FRAMES = 16;
    static final int MAX_STOMP_BYTES = 16 * 1024;
    static final int MAX_BATCH_BYTES = 512 * 1024;
    private static final Pattern ROOM = Pattern.compile("/topic/rooms/([1-9][0-9]{0,18})");
    private final ScheduledThreadPoolExecutor watchdog;
    private final Semaphore permits;
    private final long deadlineMs;
    private final int writers;
    final AtomicInteger active = new AtomicInteger();
    final AtomicInteger peak = new AtomicInteger();
    final AtomicReference<WriteTimeout> lastTimeout = new AtomicReference<>();
    private final TransactionTemplate transaction;
    private final AppUserRepository users;
    private final CurrentUserService current;
    private final ChatService chat;
    private final StompDecoder decoder = new StompDecoder();
    private final tools.jackson.databind.json.JsonMapper json = new tools.jackson.databind.json.JsonMapper();

    record Delivery(Long roomId, Long messageId, Long inboxAccountId) {}
    private final JacksonJsonSockJsMessageCodec codec = new JacksonJsonSockJsMessageCodec();

    ChatDeliveryFence(PlatformTransactionManager manager, AppUserRepository users, CurrentUserService current,
                      ChatService chat, Environment environment) {
        this.users = users;
        this.current = current;
        this.chat = chat;
        deadlineMs = environment.getProperty("app.identity.transport-write-ms", Long.class, 400L);
        writers = environment.getProperty("app.identity.transport-writers", Integer.class, 4);
        if (deadlineMs < 50 || deadlineMs > 1000 || writers < 1 || writers > 8) {
            throw new IllegalArgumentException("Invalid identity transport limits");
        }
        permits = new Semaphore(writers);
        watchdog = new ScheduledThreadPoolExecutor(writers,
                Thread.ofPlatform().daemon().name("chat-handoff-deadline-", 1).factory());
        watchdog.setRemoveOnCancelPolicy(true);
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setTimeout(2);
    }

    long deadlineMs() { return deadlineMs; }
    long stallTimeoutMs() { return Math.max(10, deadlineMs / 4); }
    int writerLimit() { return writers; }

    List<Delivery> deliveries(SockJsFrame frame) throws IOException {
        if (frame == null || frame.getType() != SockJsFrameType.MESSAGE) return List.of();
        var frames = codec.decode(frame.getFrameData());
        if (frames == null || frames.length > CACHE_FRAMES) throw denied();
        var deliveries = new ArrayList<Delivery>();
        for (String text : frames) deliveries.addAll(deliveries(ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8))));
        return deliveries.stream().distinct().toList();
    }

    List<Delivery> deliveries(ByteBuffer bytes) throws IOException {
        if (bytes.remaining() > MAX_STOMP_BYTES) throw denied();
        var frames = decoder.decode(bytes);
        if (bytes.hasRemaining() || frames.isEmpty()) throw denied();
        var deliveries = new ArrayList<Delivery>();
        for (var frame : frames) {
            if (StompHeaderAccessor.getCommand(frame.getHeaders()) != StompCommand.MESSAGE) continue;
            var destination = SimpMessageHeaderAccessor.getDestination(frame.getHeaders());
            if (destination == null) throw denied();
            Long inboxAccount = ChatInboxChannel.account(destination);
            if (inboxAccount != null) {
                var signal = ChatInboxChannel.signal(frame.getPayload());
                deliveries.add(new Delivery(signal.roomId(), signal.messageId(), inboxAccount));
                continue;
            }
            var route = ROOM.matcher(destination);
            if (!route.matches()) throw denied();
            long roomId = Long.parseLong(route.group(1));
            var data = json.readTree(frame.getPayload());
            if (data.path("roomId").asLong(-1) != roomId) throw denied();
            if ("HISTORY_CHANGED".equals(data.path("event").asString())) {
                deliveries.add(new Delivery(roomId, null, null));
            } else {
                var id = data.path("id");
                if (!id.isIntegralNumber() || id.asLong() <= 0) throw denied();
                deliveries.add(new Delivery(roomId, id.asLong(), null));
            }
        }
        return deliveries.stream().distinct().toList();
    }

    /** A successful return means one bounded write and flush completed while the shared row lock was held. */
    void write(ChatHttpSessionBinding binding, Authentication auth, ChatHttpProtocol.Connection socket,
               List<Delivery> deliveries, Handoff handoff) throws IOException {
        if (socket == null || !socket.channel().isOpen() || binding == null || !binding.active(auth) || !permits.tryAcquire()) {
            throw denied();
        }
        peak.accumulateAndGet(active.incrementAndGet(), Math::max);
        try {
            var evidence = current.evidence(auth);
            transaction.executeWithoutResult(status -> {
                var rooms = deliveries.stream().map(Delivery::roomId).filter(java.util.Objects::nonNull).distinct().sorted().toList();
                var state = users.shareAccountState(evidence.accountId()).orElseThrow();
                evidence.checkLocked(state);
                if (!binding.active(auth)
                        || deliveries.stream().anyMatch(delivery -> delivery.inboxAccountId() != null
                                && delivery.inboxAccountId() != evidence.accountId())
                        || !chat.lockLiveRooms(rooms)
                        || rooms.stream().anyMatch(room -> !chat.canAccessRoom(room, evidence.accountId()))) {
                    throw new UncheckedIOException(denied());
                }
                if (deliveries.stream().anyMatch(delivery -> delivery.messageId() != null
                        && !chat.canDeliverMessage(delivery.roomId(), evidence.accountId(), delivery.messageId()))) {
                    // A deletion may commit while a payload is queued. Drop it before handing off bytes.
                    throw new UncheckedIOException(denied());
                }
                writeWithDeadline(socket, handoff);
            });
        } catch (UncheckedIOException failure) {
            throw failure.getCause();
        } catch (RuntimeException failure) {
            throw denied();
        } finally {
            active.decrementAndGet();
            permits.release();
        }
    }

    private void writeWithDeadline(ChatHttpProtocol.Connection socket, Handoff handoff) {
        long previous = socket.wrapper().getWriteTimeout();
        // Closing a channel does not necessarily wake Tomcat's blocking writer. Limit its remaining idle wait too.
        socket.wrapper().setWriteTimeout(stallTimeoutMs());
        var armed = new AtomicBoolean(true);
        var watchdogClosedAt = new AtomicLong(-1);
        long started = System.nanoTime();
        int remotePort = socket.wrapper().getRemotePort();
        try {
            var task = watchdog.schedule(() -> {
                if (armed.compareAndSet(true, false)) {
                    abort(socket);
                    watchdogClosedAt.set(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
                }
            }, deadlineMs, TimeUnit.MILLISECONDS);
            try {
                handoff.write();
            } catch (IOException failure) {
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                abort(socket);
                if (!armed.get() || elapsed >= stallTimeoutMs() - 20) {
                    long watchdogMs = watchdogClosedAt.get();
                    lastTimeout.set(new WriteTimeout(remotePort, elapsed, watchdogMs < 0 ? elapsed : watchdogMs));
                }
                throw new UncheckedIOException(denied());
            } finally {
                if (!armed.getAndSet(false)) throw new UncheckedIOException(denied());
                task.cancel(false);
            }
        } finally {
            socket.wrapper().setWriteTimeout(previous);
        }
    }

    private static void abort(ChatHttpProtocol.Connection socket) {
        // Close the captured physical connection. Tomcat owns its wrapper and request lifecycle.
        try { socket.channel().close(); } catch (IOException ignored) { }
    }

    static IOException denied() { return new IOException("Chat transport write denied"); }

    record WriteTimeout(int remotePort, long elapsedMs, long closedMs) {}

    @PreDestroy
    void stop() { watchdog.shutdownNow(); }

    @FunctionalInterface
    interface Handoff { void write() throws IOException; }
}

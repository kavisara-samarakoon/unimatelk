package com.unimatelk.config;

import com.unimatelk.security.AccountRevocation;
import com.unimatelk.identity.AccountClosure.ArchivedRooms;
import com.unimatelk.service.ChatService;
import com.unimatelk.service.CurrentUserService;
import jakarta.annotation.PreDestroy;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompDecoder;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;
import org.springframework.web.socket.handler.WebSocketSessionDecorator;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Authorize each recipient at transport handling time, including messages already queued for delivery. */
@Component
public class ChatOutboundAuthorization implements ExecutorChannelInterceptor, WebSocketHandlerDecoratorFactory {
    private static final Pattern ROOM = Pattern.compile("/topic/rooms/([1-9][0-9]{0,18})");
    private static final int CLOSE_BATCH = 8;
    private static final long CLOSE_RETRY_MS = 50;
    // One reference per open transport, shared across its subscriptions. Never cache permissions.
    private final ConcurrentMap<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final StompDecoder decoder = new StompDecoder();
    private final CurrentUserService current;
    private final ChatService chat;
    private final Semaphore capacity = new Semaphore(512);
    // One retained obligation per admitted transport, even while a close attempt is running.
    private final LinkedHashSet<WebSocketSession> pendingClose = new LinkedHashSet<>();
    private final ScheduledThreadPoolExecutor cleanup = new ScheduledThreadPoolExecutor(1,
            Thread.ofPlatform().daemon().name("chat-revocation").factory());
    private ScheduledFuture<?> closeSweep;
    private boolean enforcing;
    private ChatBrokerAdmission admission;

    public ChatOutboundAuthorization(CurrentUserService current, ChatService chat) {
        this.current = current;
        this.chat = chat;
        cleanup.setRemoveOnCancelPolicy(true);
    }

    @Value("${app.identity.mode:compatibility}")
    void identityMode(String mode) { enforcing = "enforcing".equals(mode); }

    @Autowired(required = false)
    void admission(ChatBrokerAdmission admission) { this.admission = admission; }

    @TransactionalEventListener
    void revokeAfterCommit(AccountRevocation event) {
        sessions.values().forEach(session -> {
            try {
                if (!(session.getPrincipal() instanceof Authentication auth)) return;
                var evidence = current.evidence(auth);
                if (evidence.accountId() == event.accountId() && evidence.version() < event.version()) {
                    overloaded(session);
                }
            } catch (RuntimeException ignored) {
                // Failure to read a transport's evidence cannot authorize a write.
            }
        });
    }

    @TransactionalEventListener
    void archiveAfterCommit(ArchivedRooms event) {
        if (admission != null) admission.subscriptions.archive(event.roomIds().stream()
                .map(id -> "/topic/rooms/" + id).collect(java.util.stream.Collectors.toUnmodifiableSet()))
                .forEach(this::overloaded);
    }

    @Override
    public Message<?> beforeHandle(Message<?> message, MessageChannel channel, MessageHandler handler) {
        try {
            var headers = message.getHeaders();
            var type = SimpMessageHeaderAccessor.getMessageType(headers);
            if (type == null) return null;
            if (type != SimpMessageType.MESSAGE) return message; // CONNECTED, receipts, heartbeats, cleanup.
            String destination = SimpMessageHeaderAccessor.getDestination(headers);
            if (destination == null || (ChatInboxChannel.account(destination) == null && roomId(destination) == null)) return null;
            String sessionId = SimpMessageHeaderAccessor.getSessionId(headers);
            var session = sessionId == null ? null : sessions.get(sessionId);
            if (session == null || !session.isOpen()) return null;
            if (!ChatHttpSessionBinding.active(session.getAttributes(), session.getPrincipal())) return null;
            if (!eligible(destination, message.getPayload(), session)) return null;
            return sessions.get(sessionId) == session && !retired(session) && session.isOpen()
                    && ChatHttpSessionBinding.active(session.getAttributes(), session.getPrincipal()) ? message : null;
        } catch (RuntimeException denied) {
            // Silent drop: throwing from this channel can cause the broker to log the private payload.
            return null;
        }
    }

    private boolean eligible(String destination, Object payload, WebSocketSession session) {
        if (!admit(session)) return false;
        try {
            var user = current.requireExistingActiveSessionUser(session.getPrincipal());
            return allowed(destination, payload, user.getId());
        } finally {
            if (admission != null) admission.release();
        }
    }

    private boolean allowed(String destination, Object payload, long userId) {
        Long account = ChatInboxChannel.account(destination);
        if (account != null) {
            if (account != userId || !(payload instanceof byte[] bytes)) return false;
            var signal = ChatInboxChannel.signal(bytes);
            return signal.roomId() == null || (chat.canAccessRoom(signal.roomId(), userId)
                    && chat.canDeliverMessage(signal.roomId(), userId, signal.messageId()));
        }
        Long room = roomId(destination);
        return room != null && chat.canAccessRoom(room, userId);
    }

    private static Long roomId(String destination) {
        var room = ROOM.matcher(destination);
        return room.matches() ? Long.parseLong(room.group(1)) : null;
    }

    private boolean admit(WebSocketSession session) {
        if (retired(session)) return false;
        if (admission == null) return true;
        if (!admission.subscriptions.open(session.getId())) return false;
        if (admission.acquire()) return true;
        overloaded(session);
        return false;
    }

    void overloaded(String id) {
        var session = id == null ? null : sessions.get(id);
        if (session != null) overloaded(session);
    }

    private void overloaded(WebSocketSession session) {
        synchronized (pendingClose) {
            if (cleanup.isShutdown() || sessions.get(session.getId()) != session) return;
            pendingClose.add(session);
            if (admission != null) admission.subscriptions.retire(session);
            if (closeSweep == null || closeSweep.isDone()) {
                closeSweep = cleanup.scheduleWithFixedDelay(this::retryClosures, 0, CLOSE_RETRY_MS, TimeUnit.MILLISECONDS);
            }
        }
    }

    private boolean retired(WebSocketSession session) {
        synchronized (pendingClose) { return pendingClose.contains(session); }
    }

    private void retryClosures() {
        List<WebSocketSession> batch;
        synchronized (pendingClose) {
            batch = pendingClose.stream().limit(CLOSE_BATCH).toList();
            // Rotate before attempting a close so a failing socket cannot starve others.
            pendingClose.removeAll(batch);
            pendingClose.addAll(batch);
        }
        for (var session : batch) {
            if (sessions.get(session.getId()) != session) continue;
            var nativeSocket = GuardedChatTransports.nativeSocket(session);
            try {
                if (session.isOpen()) session.close(CloseStatus.POLICY_VIOLATION);
            } catch (IOException | RuntimeException failed) {
                // Leave the obligation in the rotation if the transport is still live.
            } finally {
                if (nativeSocket != null) {
                    // Tomcat can report WebSocket onClose before the physical connection ends.
                    try {
                        nativeSocket.close();
                    } catch (IOException failed) {
                        // The next sweep can retry if the socket stayed open.
                    }
                    if (!nativeSocket.isOpen()) endSession(session);
                } else if (!enforcing && !session.isOpen()) {
                    endSession(session);
                }
            }
        }
        synchronized (pendingClose) {
            if (pendingClose.isEmpty() && closeSweep != null) {
                closeSweep.cancel(false);
                closeSweep = null;
            }
        }
    }

    @Override
    public WebSocketHandler decorate(WebSocketHandler handler) {
        return new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                var binding = ChatHttpSessionBinding.from(session.getAttributes());
                if (binding == null || !binding.active(session.getPrincipal())) {
                    closeUntracked(session);
                    throw new IllegalStateException("Chat connection denied");
                }
                if (enforcing && (cleanup.isShutdown() || !capacity.tryAcquire())) {
                    throw new IllegalStateException("Chat capacity reached");
                }
                if (sessions.putIfAbsent(session.getId(), session) != null) {
                    if (enforcing) capacity.release();
                    throw new IllegalStateException("Chat connection denied");
                }
                try {
                    if (!binding.register(session, () -> onServletSessionEnd(session), enforcing)
                            || !binding.active(session.getPrincipal())) {
                        throw new IllegalStateException("Chat connection denied");
                    }
                    synchronized (pendingClose) {
                        if (sessions.get(session.getId()) != session || pendingClose.contains(session)) {
                            throw new IllegalStateException("Chat connection denied");
                        }
                        if (admission != null) admission.subscriptions.open(session);
                    }
                    // This gate is inside Spring's transport write buffer, checking again at the final write.
                    var guarded = new WebSocketSessionDecorator(session) {
                        @Override public void sendMessage(WebSocketMessage<?> message) throws IOException {
                            if (!attached() || !admit(session)) return;
                            try {
                                var user = current.requireExistingActiveSessionUser(getPrincipal());
                                if (!mayWrite(message, user.getId())) return;
                            } catch (RuntimeException denied) {
                                return;
                            } finally {
                                if (admission != null) admission.release();
                            }
                            if (attached()) super.sendMessage(message);
                        }

                        private boolean attached() {
                            return sessions.get(session.getId()) == session && !retired(session) && session.isOpen()
                                    && binding.active(getPrincipal());
                        }
                    };
                    super.afterConnectionEstablished(guarded);
                    if (!binding.active(session.getPrincipal())) {
                        super.afterConnectionClosed(session, CloseStatus.POLICY_VIOLATION);
                        throw new IllegalStateException("Chat connection denied");
                    }
                } catch (Exception | Error failed) {
                    onServletSessionEnd(session);
                    throw failed;
                }
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
                SocketChannel socket = GuardedChatTransports.nativeSocket(session);
                if (socket != null && socket.isOpen()) overloaded(session);
                else endSession(session);
                super.afterConnectionClosed(session, status);
            }

            @Override
            public void handleTransportError(WebSocketSession session, Throwable exception) throws Exception {
                if (enforcing) overloaded(session);
                else endSession(session);
                super.handleTransportError(session, exception);
            }
        };
    }

    private boolean mayWrite(WebSocketMessage<?> message, Long userId) {
        ByteBuffer payload = switch (message) {
            case TextMessage text -> ByteBuffer.wrap(text.asBytes());
            case BinaryMessage binary -> binary.getPayload().asReadOnlyBuffer();
            default -> null;
        };
        if (payload == null) return true; // WebSocket protocol frames have no STOMP payload.
        var frames = decoder.decode(payload);
        if (payload.hasRemaining() || frames.isEmpty()) return false;
        for (var frame : frames) {
            if (StompHeaderAccessor.getCommand(frame.getHeaders()) == StompCommand.MESSAGE) {
                String destination = SimpMessageHeaderAccessor.getDestination(frame.getHeaders());
                if (destination == null) return false;
                if (!allowed(destination, frame.getPayload(), userId)) return false;
            }
        }
        return true;
    }

    private void onServletSessionEnd(WebSocketSession session) {
        if (enforcing) overloaded(session);
        else {
            endSession(session);
            closeUntracked(session);
        }
    }

    private static void closeUntracked(WebSocketSession session) {
        try {
            session.close(CloseStatus.POLICY_VIOLATION);
        } catch (IOException | RuntimeException failed) {
            if (failed instanceof InterruptedIOException) Thread.currentThread().interrupt();
            // Binding and channel guards remain revoked even if transport termination fails.
        }
    }

    private void unregister(WebSocketSession session) {
        var binding = ChatHttpSessionBinding.from(session.getAttributes());
        if (binding != null) binding.unregister(session);
    }

    private void endSession(WebSocketSession session) {
        synchronized (pendingClose) {
            if (admission != null) admission.subscriptions.retire(session);
            pendingClose.remove(session);
            if (sessions.remove(session.getId(), session) && enforcing) capacity.release();
        }
        unregister(session);
    }

    @PreDestroy
    void clearSessions() {
        synchronized (pendingClose) {
            cleanup.shutdownNow();
        }
        sessions.values().forEach(this::endSession);
    }
}

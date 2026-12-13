package com.unimatelk.config;

import org.springframework.messaging.Message;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.broker.DefaultSubscriptionRegistry;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.socket.WebSocketSession;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Owns both pending admission and Spring's retained subscription state. */
final class ChatSubscriptions extends DefaultSubscriptionRegistry {
    private final Map<String, Connection> connections = new HashMap<>();
    private final int perSession;
    private final int aggregate;
    private int count;

    ChatSubscriptions(int perSession, int aggregate) {
        this.perSession = perSession;
        this.aggregate = aggregate;
    }

    synchronized void open(WebSocketSession session) {
        connections.put(session.getId(), new Connection(session, new HashMap<>()));
    }

    synchronized boolean open(String id) { return id != null && connections.containsKey(id); }

    synchronized void reserve(Message<?> message, SimpMessageHeaderAccessor headers) {
        String id = headers.getSubscriptionId();
        var ids = headers.getNativeHeader(StompHeaderAccessor.STOMP_ID_HEADER);
        var connection = connections.get(headers.getSessionId());
        if (id == null || id.length() > 128 || id.isBlank()
                || ids == null || ids.size() != 1 || !id.equals(ids.getFirst())
                || connection == null || count >= aggregate || connection.entries.size() >= perSession
                || connection.entries.containsKey(id)) throw new AccessDeniedException("Chat subscription denied");
        connection.entries.put(id, new Entry(headers.getDestination(), message));
        count++;
    }

    synchronized void cancel(Message<?> message) {
        var headers = message.getHeaders();
        String session = SimpMessageHeaderAccessor.getSessionId(headers);
        String id = SimpMessageHeaderAccessor.getSubscriptionId(headers);
        var connection = connections.get(session);
        var entry = connection == null ? null : connection.entries.get(id);
        if (entry != null && entry.message == message) removeSubscriptionInternal(session, id, message);
    }

    synchronized boolean retire(WebSocketSession session) {
        var connection = connections.get(session.getId());
        if (connection == null || connection.session != session) return false;
        unregisterAllSubscriptions(session.getId());
        return true;
    }

    synchronized Set<WebSocketSession> archive(Set<String> destinations) {
        var affected = new HashSet<WebSocketSession>();
        connections.forEach((session, connection) -> {
            var iterator = connection.entries.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                if (destinations.contains(entry.getValue().destination)) {
                    if (entry.getValue().retained) super.removeSubscriptionInternal(session, entry.getKey(), null);
                    iterator.remove();
                    count--;
                    affected.add(connection.session);
                }
            }
        });
        return affected;
    }

    @Override
    protected synchronized void addSubscriptionInternal(String session, String id, String destination, Message<?> message) {
        var connection = connections.get(session);
        var entry = connection == null ? null : connection.entries.get(id);
        if (entry == null || entry.message != message || entry.retained) return;
        super.addSubscriptionInternal(session, id, destination, message);
        entry.retained = true;
        entry.message = null; // A retained subscription need not keep the original message body or headers.
    }

    @Override
    protected synchronized void removeSubscriptionInternal(String session, String id, Message<?> message) {
        var connection = connections.get(session);
        if (connection != null && connection.entries.remove(id) != null) count--;
        super.removeSubscriptionInternal(session, id, message);
    }

    @Override
    public synchronized void unregisterAllSubscriptions(String session) {
        var connection = connections.remove(session);
        if (connection != null) count -= connection.entries.size();
        super.unregisterAllSubscriptions(session);
    }

    synchronized int count() { return count; }

    private record Connection(WebSocketSession session, Map<String, Entry> entries) {}

    private static final class Entry {
        final String destination;
        Message<?> message;
        boolean retained;
        Entry(String destination, Message<?> message) {
            this.destination = destination;
            this.message = message;
        }
    }
}

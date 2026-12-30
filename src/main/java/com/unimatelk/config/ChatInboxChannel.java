package com.unimatelk.config;

import tools.jackson.databind.json.JsonMapper;

import java.util.regex.Pattern;

/** Exact per-account broker route. Invalidation frames carry identifiers only. */
final class ChatInboxChannel {
    private static final Pattern TOPIC = Pattern.compile("/topic/chat-inbox/([1-9][0-9]{0,18})");
    private static final JsonMapper JSON = new JsonMapper();

    private ChatInboxChannel() {}

    static Long account(String destination) {
        if (destination == null) return null;
        var match = TOPIC.matcher(destination);
        return match.matches() ? Long.parseLong(match.group(1)) : null;
    }

    record Signal(Long roomId, Long messageId) {}

    static Signal signal(byte[] payload) {
        if (payload.length > 128) throw new IllegalArgumentException("Invalid chat inbox frame");
        var data = JSON.readTree(payload);
        String event = data.path("event").asString();
        if (("INBOX_CHANGED".equals(event) || "INBOX_REFRESH".equals(event)) && data.size() == 1) {
            return new Signal(null, null);
        }
        var room = data.path("roomId");
        var message = data.path("messageId");
        if ("INBOX_MESSAGE".equals(event) && data.size() == 3
                && room.isIntegralNumber() && room.canConvertToLong() && room.asLong() > 0
                && message.isIntegralNumber() && message.canConvertToLong() && message.asLong() > 0) {
            return new Signal(room.asLong(), message.asLong());
        }
        throw new IllegalArgumentException("Invalid chat inbox frame");
    }
}

package com.unimatelk.notification;

import com.unimatelk.domain.MatchRequest;
import org.springframework.context.ApplicationEventPublisher;

import java.util.UUID;

public record InboxEvent(Kind kind, long recipient, Long peer, Long request, String transition) {
    public enum Kind {
        ROOMMATE_REQUEST, SOCIAL_REQUEST, ROOMMATE_REOPENED, SOCIAL_REOPENED,
        REQUEST_ACCEPTED, REQUEST_DECLINED, REPORT_RESOLVED, ACCOUNT_RESTRICTED, ACCOUNT_RESTORED
    }

    public record RetirePending(long request) {}
    public record CloseAccount(long account) {}

    public static void incoming(ApplicationEventPublisher events, MatchRequest request, boolean reopened) {
        if (events == null || request.getId() == null) return;
        Kind kind = switch (request.getPurpose()) {
            case ROOMMATE -> reopened ? Kind.ROOMMATE_REOPENED : Kind.ROOMMATE_REQUEST;
            case SOCIAL -> reopened ? Kind.SOCIAL_REOPENED : Kind.SOCIAL_REQUEST;
        };
        events.publishEvent(new InboxEvent(kind, request.getToUser().getId(), request.getFromUser().getId(),
                request.getId(), reopened ? UUID.randomUUID().toString() : request.getId().toString()));
    }

    public static void requestEnded(ApplicationEventPublisher events, MatchRequest request) {
        if (events == null || request.getId() == null) return;
        events.publishEvent(new RetirePending(request.getId()));
        Kind kind = switch (request.getStatus()) {
            case "ACCEPTED" -> Kind.REQUEST_ACCEPTED;
            case "REJECTED" -> Kind.REQUEST_DECLINED;
            default -> null;
        };
        if (kind != null) events.publishEvent(new InboxEvent(kind, request.getFromUser().getId(),
                request.getToUser().getId(), request.getId(), String.valueOf(request.getUpdatedAt())));
    }

    public static void status(ApplicationEventPublisher events, long account, long version, String previous, String status) {
        if (events == null || status.equals(previous)) return;
        Kind kind = switch (status) {
            case "ACTIVE" -> "TEMP_BLOCKED".equals(previous) || "BANNED".equals(previous) ? Kind.ACCOUNT_RESTORED : null;
            case "BANNED", "TEMP_BLOCKED" -> Kind.ACCOUNT_RESTRICTED;
            default -> null;
        };
        if (kind != null) events.publishEvent(new InboxEvent(kind, account, null, null, Long.toString(version)));
    }
}

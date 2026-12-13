package com.unimatelk.notification;

import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.AccountEvidence;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Repository
public class NotificationInbox {
    private static final String PENDING = "'ROOMMATE_REQUEST','SOCIAL_REQUEST','ROOMMATE_REOPENED','SOCIAL_REOPENED'";
    private static final String VISIBLE = """
            FROM user_notification n LEFT JOIN users p ON p.id=n.peer_id
            WHERE n.recipient_id=:owner AND n.retired_at IS NULL
              AND n.created_at>UTC_TIMESTAMP(6)-INTERVAL 90 DAY
              AND (n.peer_id IS NULL OR (p.status='ACTIVE' AND p.identity_hold=FALSE
                   AND NOT EXISTS (SELECT 1 FROM blocks b WHERE b.blocker_user_id=:owner AND b.blocked_user_id=p.id)
                   AND NOT EXISTS (SELECT 1 FROM blocks b WHERE b.blocker_user_id=p.id AND b.blocked_user_id=:owner)
                   AND (n.kind NOT IN (%s) OR EXISTS (
                       SELECT 1 FROM match_requests r
                       WHERE r.id=n.request_id AND r.status='PENDING' AND r.to_user_id=:owner AND r.from_user_id=p.id
                         AND (r.purpose='SOCIAL' OR (r.purpose='ROOMMATE' AND p.roommate_seeking=TRUE AND EXISTS (
                             SELECT 1 FROM users u JOIN profiles a ON a.user_id=u.id JOIN profiles b ON b.user_id=p.id
                             WHERE u.id=:owner AND u.roommate_seeking=TRUE
                               AND UPPER(TRIM(a.gender)) IN ('MALE','FEMALE')
                               AND UPPER(TRIM(a.gender))=UPPER(TRIM(b.gender))
                         )))
                   ))))
            """.formatted(PENDING);
    private final JdbcClient jdbc;
    private final AppUserRepository accounts;

    NotificationInbox(JdbcClient jdbc, AppUserRepository accounts) {
        this.jdbc = jdbc;
        this.accounts = accounts;
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(InboxEvent event) {
        String key = event.kind() + ":" + event.recipient() + ":" + event.request() + ":" + event.transition();
        try {
            jdbc.sql("""
                    INSERT INTO user_notification(event_key,recipient_id,peer_id,request_id,kind)
                    SELECT UNHEX(SHA2(:key,256)),id,:peer,:request,:kind
                    FROM users WHERE id=:owner AND status<>'DELETED'
                    """).param("key", key).param("owner", event.recipient()).param("peer", event.peer(), Types.BIGINT)
                    .param("request", event.request(), Types.BIGINT).param("kind", event.kind().name()).update();
        } catch (DuplicateKeyException repeated) {
            // The identity column is assigned by the database. The only caller-controlled unique key is the event key.
        }
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void retire(InboxEvent.RetirePending event) {
        jdbc.sql("""
                UPDATE user_notification SET retired_at=UTC_TIMESTAMP(6)
                WHERE request_id=? AND retired_at IS NULL AND kind IN (%s)
                """.formatted(PENDING)).param(event.request()).update();
    }

    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void close(InboxEvent.CloseAccount event) {
        jdbc.sql("DELETE FROM user_notification WHERE recipient_id=? OR peer_id=?")
                .params(event.account(), event.account()).update();
    }

    @Transactional(readOnly = true)
    public Page page(long owner, long before, int limit) {
        var results = jdbc.sql("""
                SELECT n.id,n.kind,n.created_at,n.read_at IS NOT NULL
                """ + VISIBLE + " AND n.id<:before ORDER BY n.id DESC LIMIT :size")
                .param("owner", owner).param("before", before).param("size", limit + 1)
                .query((row,index) -> new Item(Long.toString(row.getLong(1)), InboxEvent.Kind.valueOf(row.getString(2)),
                        row.getObject(3, LocalDateTime.class).toInstant(ZoneOffset.UTC), row.getBoolean(4))).list();
        var page = List.copyOf(results.subList(0, Math.min(results.size(), limit)));
        return new Page(page, results.size()>limit ? page.getLast().id() : null, unread(owner));
    }

    public long unread(long owner) {
        return jdbc.sql("SELECT COUNT(*) " + VISIBLE + " AND n.read_at IS NULL").param("owner", owner).query(Long.class).single();
    }

    @Transactional
    public void markRead(AccountEvidence evidence, long id) {
        var state = accounts.lockAccountState(evidence.accountId()).orElseThrow(AccountEvidence::unauthorized);
        evidence.checkLocked(state);
        long owner = evidence.accountId();
        boolean visible = jdbc.sql("SELECT n.id " + VISIBLE + " AND n.id=:id")
                .param("owner", owner).param("id", id).query(Long.class).optional().isPresent();
        if (!visible) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Notification not found");
        jdbc.sql("UPDATE user_notification SET read_at=UTC_TIMESTAMP(6) WHERE id=? AND recipient_id=? AND read_at IS NULL")
                .params(id, owner).update();
    }

    public record Item(String id, InboxEvent.Kind kind, Instant createdAt, boolean read) {}
    public record Page(List<Item> items, String nextBefore, long unreadCount) {}
}

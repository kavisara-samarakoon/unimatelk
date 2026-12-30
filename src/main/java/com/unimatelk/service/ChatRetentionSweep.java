package com.unimatelk.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;

@Component
public class ChatRetentionSweep {
    private static final String WITHOUT_HOLD = """
                and not exists (
                    select 1 from chat_evidence_case_item scope
                    join chat_evidence_hold hold on hold.evidence_ref=scope.evidence_ref
                    where scope.message_id=chat_message_retention.message_id
                      and hold.state in ('ACTIVE','OVERDUE')
                )
            """;
    private static final Logger LOG = LoggerFactory.getLogger(ChatRetentionSweep.class);
    private final JdbcClient jdbc;
    private final StorageService storage;
    private final ChatMessageTime time;
    private final TransactionTemplate transaction;

    ChatRetentionSweep(JdbcClient jdbc, StorageService storage, ChatMessageTime time,
                       PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.time = time;
        transaction = new TransactionTemplate(manager);
        transaction.setTimeout(5);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void sweep() {
        for (int index = 0; index < 16; index++) {
            if (!Boolean.TRUE.equals(transaction.execute(status -> purgeNext(time.now())))) return;
        }
    }

    private record Expired(long id, long roomId, String attachment) {}

    private boolean purgeNext(Instant now) {
        Timestamp cutoff = Timestamp.from(now);
        var row = jdbc.sql("""
                select message_id,room_id,attachment_url from chat_message_retention
                where retry_after <= ? and expires_at <= ?
                """ + WITHOUT_HOLD + "order by retry_after,message_id limit 1").params(cutoff, cutoff).query((rs, ignored) ->
                new Expired(rs.getLong(1), rs.getLong(2), rs.getString(3))).optional();
        if (row.isEmpty()) return false;
        Expired candidate = row.get();

        // Match the deletion lock order. The row may have been cleaned by a competing worker.
        jdbc.sql("select id from chat_rooms where id=? for update").param(candidate.roomId())
                .query(Long.class).optional();
        var locked = jdbc.sql("""
                select message_id,room_id,attachment_url from chat_message_retention
                where message_id=? and retry_after<=? and expires_at<=? for update
                """).params(candidate.id(), cutoff, cutoff).query((rs, ignored) ->
                new Expired(rs.getLong(1), rs.getLong(2), rs.getString(3))).optional();
        if (locked.isEmpty()) return true;
        Expired expired = locked.get();
        boolean held = jdbc.sql("""
                select not exists (
                    select 1 from chat_message_retention where message_id=?
                """ + WITHOUT_HOLD + ")").param(expired.id()).query(Boolean.class).single();
        if (held) return true;
        try {
            if (expired.attachment() != null && !stillReferenced(expired)) {
                storage.removeChatImage(expired.roomId(), expired.attachment());
            }
        } catch (IOException failure) {
            // Erase the text on schedule. Retain only the obligation needed to retry the file removal.
            jdbc.sql("update chat_message_retention set original_content=null,retry_after=? where message_id=?")
                    .params(Timestamp.from(now.plusSeconds(60)), expired.id()).update();
            LOG.warn("Expired chat attachment removal deferred, messageId={}", expired.id());
            return true;
        }
        jdbc.sql("delete from chat_message_retention where message_id=?").param(expired.id()).update();
        return true;
    }

    private boolean stillReferenced(Expired expired) {
        return jdbc.sql("""
                select exists(select 1 from messages where attachment_url=:url)
                    or exists(select 1 from chat_message_retention where attachment_url=:url and message_id<>:id)
                    or exists(select 1 from users where picture_url=:url)
                    or exists(select 1 from profiles where profile_photo_path=:url or cover_photo_path=:url)
                """).param("url", expired.attachment()).param("id", expired.id()).query(Boolean.class).single();
    }
}

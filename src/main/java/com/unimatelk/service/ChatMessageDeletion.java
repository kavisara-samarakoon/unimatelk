package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Message;
import com.unimatelk.repo.ChatMemberRepository;
import com.unimatelk.repo.ChatRoomRepository;
import com.unimatelk.repo.MessageRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

import static org.springframework.http.HttpStatus.CONFLICT;
import static org.springframework.http.HttpStatus.NOT_FOUND;

@Service
public class ChatMessageDeletion {
    static final Duration RETENTION = Duration.ofDays(60);
    private static final Duration DELETE_WINDOW = Duration.ofMinutes(15);

    private final ChatService chat;
    private final ChatRoomRepository rooms;
    private final ChatMemberRepository members;
    private final MessageRepository messages;
    private final JdbcClient jdbc;
    private final ChatMessageTime time;

    ChatMessageDeletion(ChatService chat, ChatRoomRepository rooms, ChatMemberRepository members,
                        MessageRepository messages, JdbcClient jdbc, ChatMessageTime time) {
        this.chat = chat;
        this.rooms = rooms;
        this.members = members;
        this.messages = messages;
        this.jdbc = jdbc;
        this.time = time;
    }

    @Transactional
    public void delete(AppUser actor, Long roomId, Long messageId, boolean everyone) {
        chat.lockHistoryMember(actor, roomId);
        // Exclude the final transport handoff while visibility changes. Lock order is
        // participant accounts, room, then message, also serializing simultaneous replies.
        rooms.lockForMessageDeletion(roomId).orElseThrow(() -> new AccessDeniedException("Chat room is not accessible"));
        Message message = messages.lockInRoom(roomId, messageId)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "Message unavailable"));
        Instant now = time.now();

        if (everyone && !actor.getId().equals(message.getSender().getId())) {
            throw new AccessDeniedException("Only the sender can delete for everyone");
        }
        if (messages.lockHide(messageId, actor.getId()).isPresent()) {
            throw new ResponseStatusException(CONFLICT, "Message already removed from your view");
        }
        if (everyone) {
            // Use MySQL's timestamp epoch under the row lock. JDBC wall-clock conversion
            // must not extend the deletion window for imported or historical messages.
            long sentAt = jdbc.sql("select unix_timestamp(created_at) from messages where id=?")
                    .param(messageId).query(Long.class).single();
            Instant sent = Instant.ofEpochSecond(sentAt);
            if (message.isDeleted() || now.isBefore(sent) || !now.isBefore(sent.plus(DELETE_WINDOW))) {
                throw new ResponseStatusException(CONFLICT, "Message already deleted or the 15-minute window has closed");
            }
            retainAndRedact(message, now);
            members.bumpMessageRevision(roomId, null);
            return;
        }

        jdbc.sql("insert into chat_message_hides (message_id,user_id,hidden_at) values (?,?,?)")
                .params(messageId, actor.getId(), Timestamp.from(now)).update();
        // The peer's copy stays live until that peer also hides it. At that point only
        // retained evidence remains. Both hide records stay in place for either viewer.
        if (!message.isDeleted() && jdbc.sql("select user_id from chat_message_hides where message_id=? for share")
                .param(messageId).query(Long.class).list().size() == 2) {
            retainAndRedact(message, now);
        }
        members.bumpMessageRevision(roomId, actor.getId());
    }

    private void retainAndRedact(Message message, Instant now) {
        Timestamp expires = Timestamp.from(now.plus(RETENTION));
        jdbc.sql("""
                insert into chat_message_retention
                  (message_id,room_id,original_type,original_content,attachment_url,expires_at,retry_after)
                values (:id,:room,:type,:body,:url,:expires,:expires)
                """).param("id", message.getId()).param("room", message.getRoom().getId())
                .param("type", message.getType()).param("body", message.getContent())
                .param("url", message.getAttachmentUrl()).param("expires", expires).update();
        jdbc.sql("""
                update messages set type='DELETED', content=null, attachment_url=null, reply_to_message_id=null
                where id=?
                """).param(message.getId()).update();
    }
}

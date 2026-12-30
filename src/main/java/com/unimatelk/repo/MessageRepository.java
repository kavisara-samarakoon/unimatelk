package com.unimatelk.repo;

import com.unimatelk.domain.Message;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface MessageRepository extends JpaRepository<Message, Long> {
    String NOT_HIDDEN = """
            and not exists (
                select 1 from chat_message_hides hide where hide.message_id=m.id and hide.user_id=:viewerId
            )
            """;
    String VISIBLE_IN_ROOM = " from messages m where m.room_id=:roomId " + NOT_HIDDEN;
    String HISTORY_ORDER = " order by m.created_at desc, m.id desc";

    @Query(value = "select m.*" + VISIBLE_IN_ROOM + " and m.id <= :throughId" + HISTORY_ORDER,
            countQuery = "select count(*)" + VISIBLE_IN_ROOM + " and m.id <= :throughId", nativeQuery = true)
    Page<Message> visibleHistory(Long roomId, Long viewerId, long throughId, Pageable pageable);

    @Query(value = "select coalesce(max(m.id), 0)" + VISIBLE_IN_ROOM, nativeQuery = true)
    long latestVisibleId(Long roomId, Long viewerId);

    @Query(value = "select count(*)" + VISIBLE_IN_ROOM + " and m.id > :afterId and m.id <= :throughId", nativeQuery = true)
    long countVisibleInWindow(Long roomId, Long viewerId, long afterId, long throughId);

    @Query(value = "select m.*" + VISIBLE_IN_ROOM + " and m.id in (:ids) and m.type <> 'DELETED'", nativeQuery = true)
    List<Message> findVisibleOriginals(Long roomId, Long viewerId, Set<Long> ids);

    @Query(value = "select count(*)" + VISIBLE_IN_ROOM + " and m.id=:messageId and m.type <> 'DELETED'", nativeQuery = true)
    long countVisibleOriginal(Long roomId, Long viewerId, Long messageId);

    @Query(value = "select count(*) from chat_message_hides where message_id=:messageId and user_id=:userId",
            nativeQuery = true)
    long countHidden(Long messageId, Long userId);

    @Query(value = """
            select message_id from chat_message_hides where message_id=:messageId and user_id=:userId for share
            """, nativeQuery = true)
    Optional<Long> lockHide(Long messageId, Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from Message m where m.room.id=:roomId and m.id=:messageId")
    Optional<Message> lockInRoom(Long roomId, Long messageId);

    long countByRoomIdAndSenderIdNotAndIdIn(Long roomId, Long senderId, Set<Long> messageIds);

    List<Message> findByRoomIdAndTypeAndAttachmentUrl(Long roomId, String type, String attachmentUrl);
}

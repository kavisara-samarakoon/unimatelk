package com.unimatelk.repo;

import com.unimatelk.domain.Message;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Set;

public interface MessageRepository extends JpaRepository<Message, Long> {

    Page<Message> findByRoomIdOrderByCreatedAtDescIdDesc(Long roomId, Pageable pageable);

    @Query("select coalesce(max(m.id), 0) from Message m where m.room.id = :roomId")
    long latestIdInRoom(Long roomId);

    Page<Message> findByRoomIdAndIdLessThanEqualOrderByCreatedAtDescIdDesc(Long roomId, long throughId, Pageable pageable);

    long countByRoomIdAndIdGreaterThanAndIdLessThanEqual(Long roomId, long afterId, long throughId);

    long countByRoomIdAndSenderIdNotAndIdIn(Long roomId, Long senderId, Set<Long> messageIds);

    List<Message> findByRoomIdAndTypeAndAttachmentUrl(Long roomId, String type, String attachmentUrl);
}

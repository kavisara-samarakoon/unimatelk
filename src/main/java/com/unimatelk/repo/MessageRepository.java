package com.unimatelk.repo;

import com.unimatelk.domain.Message;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Set;

public interface MessageRepository extends JpaRepository<Message, Long> {

    Page<Message> findByRoomIdOrderByCreatedAtDescIdDesc(Long roomId, Pageable pageable);

    long countByRoomIdAndSenderIdNotAndIdIn(Long roomId, Long senderId, Set<Long> messageIds);

    List<Message> findByRoomIdAndTypeAndAttachmentUrl(Long roomId, String type, String attachmentUrl);
}

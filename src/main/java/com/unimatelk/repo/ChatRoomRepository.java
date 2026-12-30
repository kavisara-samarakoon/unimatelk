package com.unimatelk.repo;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.ChatRoom;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ChatRoomRepository extends JpaRepository<ChatRoom, Long> {

    @Query("""
            select r from ChatRoom r
            join ChatMember m on m.room = r
            where m.user = :user
            order by r.id desc
            """
    )
    List<ChatRoom> findRoomsForUser(@Param("user") AppUser user);

    @Query(value = "select id from chat_rooms where id=:roomId for update", nativeQuery = true)
    Optional<Long> lockForMessageDeletion(Long roomId);

    @Query(value = """
            SELECT id FROM chat_rooms WHERE id IN (:ids) AND archived_at IS NULL ORDER BY id FOR SHARE
            """, nativeQuery = true)
    List<Long> shareLiveRooms(@Param("ids") List<Long> roomIds);
}

package com.unimatelk.repo;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.ChatMember;
import com.unimatelk.domain.ChatRoom;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface ChatMemberRepository extends JpaRepository<ChatMember, Long> {

    boolean existsByRoomAndUser(ChatRoom room, AppUser user);

    List<ChatMember> findByRoom(ChatRoom room);

    @Query(value = """
            select count(*) from chat_members actor
            join users viewer on viewer.id = actor.user_id
            join chat_members peer on peer.room_id = actor.room_id and peer.user_id <> actor.user_id
            join users other on other.id = peer.user_id
            where actor.room_id = :roomId and actor.user_id = :userId
              and cast(viewer.status as binary) = 'ACTIVE' and cast(other.status as binary) = 'ACTIVE'
              and (select count(*) from chat_members m where m.room_id = actor.room_id) = 2
              and not exists (select 1 from blocks b
                   where (b.blocker_user_id = actor.user_id and b.blocked_user_id = peer.user_id)
                      or (b.blocker_user_id = peer.user_id and b.blocked_user_id = actor.user_id))
            """, nativeQuery = true)
    long countAccessiblePeers(@Param("roomId") Long roomId, @Param("userId") Long userId);

    @Query(value = """
            select a.room_id from chat_members a
            join chat_members b on a.room_id = b.room_id
            where a.user_id = :u1 and b.user_id = :u2
            order by a.room_id
            limit 1 for update
            """, nativeQuery = true)
    List<Long> lockCommonRoomId(@Param("u1") Long user1Id, @Param("u2") Long user2Id);
}

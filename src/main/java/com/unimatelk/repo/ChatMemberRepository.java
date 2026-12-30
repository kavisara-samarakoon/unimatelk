package com.unimatelk.repo;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.ChatMember;
import com.unimatelk.domain.ChatRoom;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface ChatMemberRepository extends JpaRepository<ChatMember, Long> {

    boolean existsByRoomAndUser(ChatRoom room, AppUser user);

    List<ChatMember> findByRoom(ChatRoom room);

    List<ChatMember> findByRoomId(Long roomId);

    interface RoomPeer {
        Long getUserId();
        String getName();
        String getPicture();
    }

    @Query("""
            select peer.id as userId, peer.name as name,
                   coalesce(nullif(trim(profile.profilePhotoPath), ''), peer.pictureUrl) as picture
            from ChatMember membership
            join membership.user peer
            left join Profile profile on profile.user = peer
            where membership.room = :room and peer.id <> :viewerId
            """)
    Optional<RoomPeer> findRoomPeer(ChatRoom room, Long viewerId);

    @Query(value = "select muted from chat_members where room_id = :roomId and user_id = :userId",
            nativeQuery = true)
    boolean isMuted(Long roomId, Long userId);

    @Modifying
    @Query(value = "update chat_members set muted = :muted where id = :memberId and muted <> :muted",
            nativeQuery = true)
    int updateMute(Long memberId, boolean muted);

    interface UnreadMessage {
        Long getMessageId();
        long getUnreadCount();
    }

    @Query(value = """
            select message.id as messageId, count(*) over () as unreadCount
            from chat_members member
            join messages message on message.room_id = member.room_id and message.sender_user_id <> member.user_id
            where member.room_id = :roomId and member.user_id = :userId
              and message.type <> 'DELETED'
              and not exists (select 1 from chat_message_hides hidden
                  where hidden.message_id=message.id and hidden.user_id=member.user_id)
              and not exists (select 1 from chat_message_reads seen
                  where seen.member_id = member.id and seen.message_id = message.id)
            order by message.id desc
            limit 32
            """, nativeQuery = true)
    List<UnreadMessage> findRecentUnread(Long roomId, Long userId);

    @Modifying
    @Query(value = """
            insert into chat_message_reads (member_id, message_id)
            select member.id, message.id from chat_members member
            join messages message on message.room_id = member.room_id and message.sender_user_id <> member.user_id
            where member.id = :memberId and message.id in (:messageIds)
            on duplicate key update member_id = chat_message_reads.member_id
            """, nativeQuery = true)
    void recordRead(Long memberId, Set<Long> messageIds);

    @Query(value = "select message_revision from chat_members where room_id=:roomId and user_id=:userId",
            nativeQuery = true)
    long messageRevision(Long roomId, Long userId);

    @Modifying
    @Query(value = """
            update chat_members set message_revision=message_revision+1
            where room_id=:roomId and (:userId is null or user_id=:userId)
            """, nativeQuery = true)
    void bumpMessageRevision(Long roomId, Long userId);

    @Query(value = """
            select count(*) from chat_members actor
            join users viewer on viewer.id = actor.user_id
            join chat_members peer on peer.room_id = actor.room_id and peer.user_id <> actor.user_id
            join users other on other.id = peer.user_id
            join chat_rooms room on room.id = actor.room_id
            where actor.room_id = :roomId and actor.user_id = :userId
              and room.archived_at is null
              and cast(viewer.status as binary) = 'ACTIVE' and cast(other.status as binary) = 'ACTIVE'
              and (select count(*) from chat_members m where m.room_id = actor.room_id) = 2
              and not exists (select 1 from blocks b
                   where (b.blocker_user_id = actor.user_id and b.blocked_user_id = peer.user_id)
                      or (b.blocker_user_id = peer.user_id and b.blocked_user_id = actor.user_id))
            """, nativeQuery = true)
    long countAccessiblePeers(@Param("roomId") Long roomId, @Param("userId") Long userId);

    @Query(value = """
            select count(*) from chat_members actor
            join chat_rooms room on room.id=actor.room_id
            join users viewer on viewer.id=actor.user_id
            join chat_members peer on peer.room_id=actor.room_id and peer.user_id<>actor.user_id
            join users other on other.id=peer.user_id
            where actor.room_id=:roomId and actor.user_id=:userId
              and room.archived_at is not null and room.history_blocked=false
              and binary viewer.status='ACTIVE' and binary other.status='DELETED'
              and (select count(*) from chat_members m where m.room_id=room.id)=2
              and not exists (select 1 from blocks b
                   where (b.blocker_user_id=actor.user_id and b.blocked_user_id=peer.user_id)
                      or (b.blocker_user_id=peer.user_id and b.blocked_user_id=actor.user_id))
            """, nativeQuery = true)
    long countArchivedPeers(@Param("roomId") Long roomId, @Param("userId") Long userId);

    @Query(value = """
            select a.room_id from chat_members a
            join chat_members b on a.room_id = b.room_id
            where a.user_id = :u1 and b.user_id = :u2
            order by a.room_id
            limit 1 for update
            """, nativeQuery = true)
    List<Long> lockCommonRoomId(@Param("u1") Long user1Id, @Param("u2") Long user2Id);
}

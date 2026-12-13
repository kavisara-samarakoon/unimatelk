package com.unimatelk.repo;

import com.unimatelk.domain.MatchRequest;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface MatchRequestRepository extends JpaRepository<MatchRequest, Long> {

    interface Participants {
        Long getFromId();
        Long getToId();
    }

    @Query("select r.fromUser.id as fromId, r.toUser.id as toId from MatchRequest r where r.id = :id")
    Optional<Participants> findParticipants(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select r from MatchRequest r
            where (r.fromUser.id = :a and r.toUser.id = :b)
               or (r.fromUser.id = :b and r.toUser.id = :a)
            order by r.id
            """)
    List<MatchRequest> lockBetween(@Param("a") Long a, @Param("b") Long b);

    // ✅ used for incoming requests list (receiver side)
    List<MatchRequest> findByToUserAndStatusOrderByCreatedAtDesc(com.unimatelk.domain.AppUser toUser, String status);

    // ✅ used for outgoing requests list (sender side)
    List<MatchRequest> findByFromUserAndStatusOrderByCreatedAtDesc(com.unimatelk.domain.AppUser fromUser, String status);

    // ✅ used for validation like "already requested"
    boolean existsByFromUserAndToUserAndStatus(com.unimatelk.domain.AppUser fromUser,
                                               com.unimatelk.domain.AppUser toUser,
                                               String status);

    // ✅ ✅ ✅ FIX: Friends list (all ACCEPTED where user is sender OR receiver)
    @Query("""
        select r from MatchRequest r
        join fetch r.fromUser
        join fetch r.toUser
        where r.status = 'ACCEPTED'
          and (r.fromUser.id = :uid or r.toUser.id = :uid)
          and not exists (
              select b from Block b
              where (b.blocker = r.fromUser and b.blocked = r.toUser)
                 or (b.blocker = r.toUser and b.blocked = r.fromUser)
          )
        order by r.createdAt desc, r.id desc
    """)
    List<MatchRequest> findAcceptedForUser(@Param("uid") Long uid);
}

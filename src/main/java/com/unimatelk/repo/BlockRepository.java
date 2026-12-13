package com.unimatelk.repo;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Block;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface BlockRepository extends JpaRepository<Block, Long> {

    @Query(value = "select * from blocks where blocker_user_id = :actor and blocked_user_id = :target for update",
            nativeQuery = true)
    Optional<Block> lockDirected(@Param("actor") Long actor, @Param("target") Long target);

    @Query("""
            select count(b) > 0 from Block b
            where (b.blocker = :a and b.blocked = :b)
               or (b.blocker = :b and b.blocked = :a)
            """)
    boolean existsEitherDirection(@Param("a") AppUser a, @Param("b") AppUser b);

    @Query(value = """
            select * from blocks
            where (blocker_user_id = :a and blocked_user_id = :b)
               or (blocker_user_id = :b and blocked_user_id = :a)
            for update
            """, nativeQuery = true)
    List<Block> lockBetween(@Param("a") Long a, @Param("b") Long b);

    @Query("select b.blocked.id from Block b where b.blocker = :u")
    List<Long> findBlockedIdsByBlocker(@Param("u") AppUser user);

    @Query("select b.blocker.id from Block b where b.blocked = :u")
    List<Long> findBlockerIdsWhoBlocked(@Param("u") AppUser user);

    @Query("select b from Block b join fetch b.blocked where b.blocker = :u order by b.createdAt desc, b.id desc")
    List<Block> findByBlockerOrderByCreatedAtDescIdDesc(@Param("u") AppUser user);

}

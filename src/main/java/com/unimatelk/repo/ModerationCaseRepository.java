package com.unimatelk.repo;

import com.unimatelk.domain.ModerationCase;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.Optional;

public interface ModerationCaseRepository extends JpaRepository<ModerationCase, Long> {

    // The account is locked first. Read the ID from the current database state, independent of JPA's snapshot.
    @Query(value = """
            SELECT id FROM moderation_cases FORCE INDEX (fk_case_reported)
            WHERE reported_user_id = :accountId AND BINARY status = 'OPEN'
            ORDER BY created_at DESC, id DESC LIMIT 1 FOR UPDATE
            """, nativeQuery = true)
    Optional<Long> lockLatestOpenId(long accountId);

    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE moderation_cases
            SET status = 'RESOLVED', action = :action, resolution_note = :note,
                resolved_at = :resolvedAt, resolved_by_user_id = :staffId
            WHERE id = :caseId AND BINARY status = 'OPEN'
            """, nativeQuery = true)
    int resolveOpen(long caseId, String action, String note, Instant resolvedAt, long staffId);

    Page<ModerationCase> findByStatusOrderByCreatedAtDesc(String status, Pageable pageable);
}

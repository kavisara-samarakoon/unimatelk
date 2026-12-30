package com.unimatelk.evidence;

import com.unimatelk.service.ChatMessageTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.UUID;

@Component
public class EvidenceReviewSweep {
    private static final Logger LOG = LoggerFactory.getLogger(EvidenceReviewSweep.class);
    private final JdbcClient jdbc;
    private final ChatMessageTime clock;
    private final EvidenceAudit audit;
    private final TransactionTemplate transaction;

    EvidenceReviewSweep(JdbcClient jdbc, ChatMessageTime clock, EvidenceAudit audit, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.audit = audit;
        transaction = new TransactionTemplate(manager);
        transaction.setTimeout(5);
    }

    private record Due(UUID id, UUID ref) {}

    // Run even while the disclosure switch is off. Downtime does not release an active hold.
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void sweep() {
        for (int count = 0; count < 16; count++) {
            if (!Boolean.TRUE.equals(transaction.execute(status -> advanceNext()))) return;
        }
    }

    private boolean advanceNext() {
        LocalDateTime now = EvidenceGovernance.utc(clock.now());
        if (advance("ACTIVE", "review_due_at", "OVERDUE", EvidenceAudit.Action.HOLD_OVERDUE, now)) return true;
        return advance("PENDING", "proposal_deadline", "EXPIRED", EvidenceAudit.Action.HOLD_EXPIRE, now);
    }

    private boolean advance(String oldState, String deadlineColumn, String newState,
                            EvidenceAudit.Action action, LocalDateTime now) {
        // Both state and column choices are fixed in advanceNext.
        var selected = jdbc.sql("""
                select bin_to_uuid(hold_id),bin_to_uuid(evidence_ref) from chat_evidence_hold
                where state=? and %s<=? order by %s,hold_id limit 1 for update skip locked
                """.formatted(deadlineColumn, deadlineColumn)).params(oldState, now)
                .query((rs, ignored) -> new Due(UUID.fromString(rs.getString(1)), UUID.fromString(rs.getString(2))))
                .optional();
        if (selected.isEmpty()) return false;
        Due due = selected.get();
        long caseId = jdbc.sql("select case_id from chat_evidence_case_item where evidence_ref=uuid_to_bin(?)")
                .param(due.ref().toString()).query(Long.class).single();
        jdbc.sql("update chat_evidence_hold set state=? where hold_id=uuid_to_bin(?)")
                .params(newState, due.id().toString()).update();
        audit.append(null, caseId, due.ref(), due.id(), action, EvidenceAudit.Outcome.SUCCESS);
        if ("OVERDUE".equals(newState)) LOG.warn("Evidence hold review overdue, caseId={}, holdId={}", caseId, due.id());
        return true;
    }
}

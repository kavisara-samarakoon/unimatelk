package com.unimatelk.evidence;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
class EvidenceAudit {
    enum Action {
        READ_TEXT, READ_ATTACHMENT, HOLD_PROPOSE, HOLD_APPROVE, HOLD_ACTIVATE,
        HOLD_INSPECT, HOLD_REVIEW, HOLD_RELEASE, HOLD_WITHDRAW, HOLD_OVERDUE, HOLD_EXPIRE
    }

    enum Outcome { SUCCESS, DISCLOSURE_INITIATED, DENIED, FAILED }

    private final JdbcClient jdbc;

    EvidenceAudit(JdbcClient jdbc) { this.jdbc = jdbc; }

    void append(Long actor, long caseId, UUID evidenceRef, UUID holdId, Action action, Outcome outcome) {
        if (jdbc.sql("""
                insert into chat_evidence_audit (actor_account_id,case_id,evidence_ref,hold_id,action,outcome)
                values (:actor,:caseId,uuid_to_bin(:ref),uuid_to_bin(:hold),:action,:outcome)
                """).param("actor", actor).param("caseId", caseId).param("ref", evidenceRef.toString())
                .param("hold", holdId == null ? null : holdId.toString()).param("action", action.name())
                .param("outcome", outcome.name()).update() != 1) {
            throw new IllegalStateException("Evidence audit append failed");
        }
    }
}

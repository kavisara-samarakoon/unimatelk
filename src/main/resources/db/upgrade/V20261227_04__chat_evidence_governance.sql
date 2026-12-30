-- Grants and exact evidence links are provisioned by a protected operator, outside the serving role.
CREATE TABLE chat_evidence_case_grant (
    case_id BIGINT NOT NULL,
    account_id BIGINT NOT NULL,
    credential_version BIGINT NOT NULL,
    authority ENUM('READER','HOLD_AUTHORIZER','HOLD_REVIEWER') NOT NULL,
    approved_by_operator BIGINT NOT NULL,
    approved_at DATETIME(6) NOT NULL,
    valid_until DATETIME(6) NOT NULL,
    revoked_at DATETIME(6) NULL,
    PRIMARY KEY (case_id, account_id),
    CONSTRAINT fk_evidence_grant_case FOREIGN KEY (case_id) REFERENCES moderation_cases(id),
    CONSTRAINT fk_evidence_grant_account FOREIGN KEY (account_id) REFERENCES users(id),
    CONSTRAINT ck_evidence_grant CHECK (
        approved_by_operator > 0 AND valid_until > approved_at
        AND (revoked_at IS NULL OR revoked_at >= approved_at)
    )
) ENGINE=InnoDB;

CREATE TABLE chat_evidence_case_item (
    evidence_ref BINARY(16) NOT NULL,
    case_id BIGINT NOT NULL,
    message_id BIGINT NOT NULL,
    approved_by_operator BIGINT NOT NULL,
    approved_at DATETIME(6) NOT NULL,
    PRIMARY KEY (evidence_ref),
    UNIQUE KEY uk_evidence_case_message (case_id, message_id),
    INDEX idx_evidence_message (message_id, evidence_ref),
    CONSTRAINT fk_evidence_item_case FOREIGN KEY (case_id) REFERENCES moderation_cases(id),
    CONSTRAINT ck_evidence_item CHECK (message_id > 0 AND approved_by_operator > 0)
    -- Preserve the exact scope in historical events after the retained original is purged.
) ENGINE=InnoDB;

CREATE TABLE chat_evidence_hold (
    hold_id BINARY(16) NOT NULL,
    evidence_ref BINARY(16) NOT NULL,
    kind ENUM('LEGAL','SAFETY') NOT NULL,
    justification VARCHAR(1000) NOT NULL,
    state ENUM('PENDING','ACTIVE','OVERDUE','RELEASED','EXPIRED','WITHDRAWN') NOT NULL,
    proposed_by BIGINT NOT NULL,
    proposed_at DATETIME(6) NOT NULL,
    proposal_deadline DATETIME(6) NOT NULL,
    first_approver BIGINT NULL,
    first_approved_at DATETIME(6) NULL,
    second_approver BIGINT NULL,
    activated_at DATETIME(6) NULL,
    review_due_at DATETIME(6) NULL,
    released_at DATETIME(6) NULL,
    PRIMARY KEY (hold_id),
    INDEX idx_evidence_hold_scope (evidence_ref, state, review_due_at),
    INDEX idx_evidence_hold_pending (state, proposal_deadline, hold_id),
    INDEX idx_evidence_hold_review (state, review_due_at, hold_id),
    CONSTRAINT fk_evidence_hold_scope FOREIGN KEY (evidence_ref) REFERENCES chat_evidence_case_item(evidence_ref),
    CONSTRAINT ck_evidence_hold_actors CHECK (
        proposed_by > 0 AND (first_approver IS NULL OR (first_approver > 0 AND first_approver <> proposed_by))
        AND (second_approver IS NULL OR
            (first_approver IS NOT NULL AND second_approver > 0 AND second_approver <> proposed_by
             AND second_approver <> first_approver))
    ),
    CONSTRAINT ck_evidence_hold_transitions CHECK (
        (first_approver IS NULL) = (first_approved_at IS NULL)
        AND (second_approver IS NULL) = (activated_at IS NULL)
        AND (second_approver IS NULL) = (review_due_at IS NULL)
        AND ((state IN ('ACTIVE','OVERDUE','RELEASED')) = (second_approver IS NOT NULL))
        AND ((state IN ('RELEASED','WITHDRAWN')) = (released_at IS NOT NULL))
        AND proposal_deadline > proposed_at AND CHAR_LENGTH(TRIM(justification)) BETWEEN 1 AND 1000
    )
) ENGINE=InnoDB;

-- The serving role appends events. Only the independent audit database principal can read them.
-- Deliberately no foreign keys so historical events survive case and account lifecycle operations.
CREATE TABLE chat_evidence_audit (
    event_id BIGINT NOT NULL AUTO_INCREMENT,
    occurred_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    actor_account_id BIGINT NULL,
    case_id BIGINT NOT NULL,
    evidence_ref BINARY(16) NOT NULL,
    hold_id BINARY(16) NULL,
    action ENUM(
        'READ_TEXT','READ_ATTACHMENT','HOLD_PROPOSE','HOLD_APPROVE','HOLD_ACTIVATE',
        'HOLD_INSPECT','HOLD_REVIEW','HOLD_RELEASE','HOLD_WITHDRAW','HOLD_OVERDUE','HOLD_EXPIRE'
    ) NOT NULL,
    outcome ENUM('SUCCESS','DISCLOSURE_INITIATED','DENIED','FAILED') NOT NULL,
    PRIMARY KEY (event_id),
    INDEX idx_evidence_audit_case (case_id, occurred_at, event_id),
    CONSTRAINT ck_evidence_audit_actor CHECK (actor_account_id IS NULL OR actor_account_id > 0),
    CONSTRAINT ck_evidence_audit_case CHECK (case_id > 0)
) ENGINE=InnoDB;

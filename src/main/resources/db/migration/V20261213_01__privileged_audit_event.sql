CREATE TABLE privileged_audit_event (
    event_id BINARY(16) NOT NULL,
    correlation_id BINARY(16) NOT NULL,
    occurred_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    actor_kind ENUM('STAFF','SYSTEM','OPERATOR') NOT NULL,
    actor_id BIGINT NULL,
    target_kind ENUM('ACCOUNT','REPORT','CASE','USER_LIST','REPORT_LIST','CASE_LIST') NOT NULL,
    target_id BIGINT NULL,
    subject_account_id BIGINT NULL,
    action ENUM(
        'ACCOUNT_ROLE_CHANGE','ACCOUNT_STATUS_CHANGE','AUTOMATED_RESTRICTION',
        'REPORT_RESOLVE','MODERATION_DECISION','HOLD_PLACE','HOLD_RELEASE',
        'STAFF_APPROVAL_GRANT','STAFF_APPROVAL_REVOKE',
        'STAFF_MFA_ENROLL','STAFF_AUTHENTICATOR_REMOVE','STAFF_RECOVERY','STAFF_SESSION_REVOKE','STAFF_OFFBOARD',
        'USER_LIST_READ','USER_DETAIL_READ','REPORT_LIST_READ','CASE_LIST_READ',
        'PROFILE_EXCEPTION_READ','USER_SUMMARY_EXCEPTION_READ','PROFILE_MEDIA_EXCEPTION_READ'
    ) NOT NULL,
    outcome ENUM('SUCCESS','NO_CHANGE','DISCLOSURE_INITIATED','DENIED','FAILED') NOT NULL,
    from_state ENUM('STUDENT','ADMIN','ACTIVE','TEMP_BLOCKED','BANNED','OPEN','RESOLVED') NULL,
    to_state ENUM('STUDENT','ADMIN','ACTIVE','TEMP_BLOCKED','BANNED','OPEN','RESOLVED') NULL,
    reason_code ENUM(
        'NO_ACTION','TEMP_BLOCK','BAN','UNBLOCK','REPORT_THRESHOLD',
        'AUTHENTICATION_REQUIRED','ACCESS_DENIED','INVALID_INPUT','NOT_FOUND','CONFLICT','OPERATION_FAILED'
    ) NULL,
    PRIMARY KEY (event_id),
    INDEX ix_privileged_audit_time (occurred_at, event_id),
    INDEX ix_privileged_audit_correlation (correlation_id),
    CONSTRAINT ck_privileged_audit_actor CHECK (
        (actor_kind = 'SYSTEM' AND actor_id IS NULL)
        OR (actor_kind IN ('STAFF','OPERATOR') AND actor_id IS NOT NULL AND actor_id > 0)
    ),
    CONSTRAINT ck_privileged_audit_target CHECK (
        (target_kind IN ('USER_LIST','REPORT_LIST','CASE_LIST') AND target_id IS NULL)
        OR (target_kind IN ('ACCOUNT','REPORT','CASE') AND
            ((target_id IS NOT NULL AND target_id > 0) OR (target_id IS NULL AND outcome IN ('DENIED','FAILED'))))
    ),
    CONSTRAINT ck_privileged_audit_codes CHECK (
        action <> '' AND outcome <> '' AND (from_state IS NULL OR from_state <> '')
        AND (to_state IS NULL OR to_state <> '') AND (reason_code IS NULL OR reason_code <> '')
    ),
    CONSTRAINT ck_privileged_audit_subject CHECK (subject_account_id IS NULL OR subject_account_id > 0)
) ENGINE=InnoDB;

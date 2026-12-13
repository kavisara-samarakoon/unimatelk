CREATE TABLE staff_mfa_enrollment (
    id BINARY(16) PRIMARY KEY,
    account_id BIGINT NOT NULL,
    credential_version BIGINT NOT NULL,
    authorization_digest BINARY(32) NOT NULL UNIQUE,
    expires_at DATETIME(6) NOT NULL,
    consumed_at DATETIME(6) NULL,
    operator_verified_at DATETIME(6) NULL,
    revoked_at DATETIME(6) NULL,
    CONSTRAINT fk_staff_enrollment_approval FOREIGN KEY (account_id)
        REFERENCES auth_staff_approval(account_id) ON DELETE CASCADE,
    CONSTRAINT ck_staff_enrollment_verified CHECK (operator_verified_at IS NULL OR consumed_at IS NOT NULL)
) ENGINE=InnoDB;

CREATE TABLE staff_webauthn_credential (
    credential_id VARBINARY(1023) PRIMARY KEY,
    account_id BIGINT NOT NULL,
    enrollment_id BINARY(16) NOT NULL UNIQUE,
    public_key VARBINARY(2048) NOT NULL,
    aaguid BINARY(16) NOT NULL,
    signature_count BIGINT UNSIGNED NOT NULL,
    backup_eligible BOOLEAN NOT NULL,
    backed_up BOOLEAN NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT (UTC_TIMESTAMP(6)),
    last_verified_at DATETIME(6) NULL,
    revoked_at DATETIME(6) NULL,
    INDEX ix_staff_credential_account (account_id, revoked_at),
    CONSTRAINT fk_staff_credential_account FOREIGN KEY (account_id) REFERENCES users(id),
    CONSTRAINT ck_staff_credential_counter CHECK (signature_count <= 4294967295),
    CONSTRAINT ck_staff_credential_backup CHECK (backed_up = FALSE OR backup_eligible = TRUE)
) ENGINE=InnoDB;

-- Credential tombstones keep their unique IDs. Deleting an approval removes its enrollment
-- anchors, making the old credential rows unusable even if the approval is later restored.
ALTER TABLE privileged_audit_event MODIFY action ENUM(
    'ACCOUNT_ROLE_CHANGE','ACCOUNT_STATUS_CHANGE','AUTOMATED_RESTRICTION',
    'REPORT_RESOLVE','MODERATION_DECISION','HOLD_PLACE','HOLD_RELEASE',
    'STAFF_APPROVAL_GRANT','STAFF_APPROVAL_REVOKE',
    'STAFF_MFA_ENROLL','STAFF_AUTHENTICATOR_REMOVE','STAFF_RECOVERY','STAFF_SESSION_REVOKE','STAFF_OFFBOARD',
    'USER_LIST_READ','USER_DETAIL_READ','REPORT_LIST_READ','CASE_LIST_READ',
    'PROFILE_EXCEPTION_READ','USER_SUMMARY_EXCEPTION_READ','PROFILE_MEDIA_EXCEPTION_READ',
    'STAFF_ENROLLMENT_AUTHORIZE','STAFF_AUTHENTICATOR_REGISTER','STAFF_MFA_ASSERT','STAFF_MFA_STEP_UP'
) NOT NULL;

ALTER TABLE users
  MODIFY email VARCHAR(320) NULL,
  MODIFY created_at TIMESTAMP NULL DEFAULT CURRENT_TIMESTAMP,
  MODIFY auth_provider VARCHAR(20) NULL DEFAULT 'GOOGLE',
  ADD COLUMN deleted_at DATETIME(3) NULL,
  ADD COLUMN profile_cleanup_after DATETIME(3) NULL,
  ADD INDEX ix_users_profile_cleanup (profile_cleanup_after),
  ADD CONSTRAINT ck_users_terminal_account CHECK (
    (BINARY status <> BINARY 'DELETED' AND email IS NOT NULL AND created_at IS NOT NULL
      AND auth_provider IS NOT NULL AND deleted_at IS NULL AND profile_cleanup_after IS NULL)
    OR (BINARY status = BINARY 'DELETED' AND BINARY role = BINARY 'STUDENT'
      AND deleted_at IS NOT NULL AND BINARY name = BINARY 'Deleted account' AND email IS NULL
      AND verified_email IS NULL AND email_verified_at IS NULL AND email_verification_method IS NULL
      AND auth_provider IS NULL AND google_issuer IS NULL AND google_subject IS NULL AND password_hash IS NULL
      AND reset_token IS NULL AND reset_token_expires_at IS NULL AND reset_token_digest IS NULL
      AND reset_digest_expires_at IS NULL AND picture_url IS NULL AND created_at IS NULL
      AND last_active_at IS NULL AND credentials_changed_at IS NULL
      AND (profile_cleanup_after IS NULL OR profile_cleanup_after >= deleted_at)));

ALTER TABLE chat_rooms
  ADD COLUMN archived_at DATETIME(3) NULL,
  ADD COLUMN history_blocked BOOLEAN NOT NULL DEFAULT FALSE,
  ADD CONSTRAINT ck_chat_room_history_block CHECK (history_blocked = FALSE OR archived_at IS NOT NULL);

ALTER TABLE auth_mail_admission ADD COLUMN closure_epoch BIGINT NOT NULL DEFAULT 0;

CREATE TABLE auth_reenrollment_hold (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  case_id BIGINT NOT NULL,
  identifier_kind VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  key_version INT NOT NULL,
  identifier_digest BINARY(32) NULL,
  justification VARCHAR(1000) NOT NULL,
  created_at DATETIME(3) NOT NULL,
  created_by BIGINT NOT NULL,
  released_at DATETIME(3) NULL,
  released_by BIGINT NULL,
  release_reason VARCHAR(1000) NULL,
  INDEX ix_reenrollment_identifier (identifier_kind, key_version, identifier_digest, released_at),
  INDEX ix_reenrollment_active_version (released_at, key_version),
  INDEX ix_reenrollment_case (case_id, released_at),
  CONSTRAINT fk_reenrollment_case FOREIGN KEY (case_id) REFERENCES moderation_cases(id),
  CONSTRAINT fk_reenrollment_creator FOREIGN KEY (created_by) REFERENCES users(id),
  CONSTRAINT fk_reenrollment_releaser FOREIGN KEY (released_by) REFERENCES users(id),
  CONSTRAINT ck_reenrollment_kind CHECK (identifier_kind IN ('EMAIL','GOOGLE') AND key_version > 0),
  CONSTRAINT ck_reenrollment_justification CHECK (CHAR_LENGTH(TRIM(justification)) > 0),
  CONSTRAINT ck_reenrollment_release CHECK (
    (identifier_digest IS NOT NULL AND released_at IS NULL AND released_by IS NULL AND release_reason IS NULL)
    OR (released_at IS NOT NULL AND released_by IS NOT NULL AND release_reason IS NOT NULL
        AND identifier_digest IS NULL AND released_at >= created_at AND CHAR_LENGTH(TRIM(release_reason)) > 0))
) ENGINE=InnoDB;

DELIMITER //
CREATE TRIGGER auth_users_terminal_update BEFORE UPDATE ON users FOR EACH ROW
BEGIN
  IF BINARY OLD.status = BINARY 'DELETED'
      AND (BINARY NEW.status <> BINARY 'DELETED' OR NOT (NEW.deleted_at <=> OLD.deleted_at)
           OR NEW.id <> OLD.id OR NEW.credential_version < OLD.credential_version
           OR NEW.account_row_version < OLD.account_row_version) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'A closed student account cannot be restored';
  END IF;
END//
DELIMITER ;

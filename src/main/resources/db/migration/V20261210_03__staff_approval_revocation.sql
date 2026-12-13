CREATE TABLE auth_staff_approval (
  account_id BIGINT PRIMARY KEY,
  CONSTRAINT fk_staff_approval_account FOREIGN KEY (account_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- Changes are made in a drained maintenance window, locking the affected users first.
-- Advance both versions and clear outstanding recovery material in the same transaction.
DELIMITER //
CREATE TRIGGER auth_staff_approval_insert AFTER INSERT ON auth_staff_approval
FOR EACH ROW
BEGIN
  UPDATE users SET credential_version = credential_version + 1, account_row_version = account_row_version + 1,
      reset_token_digest = NULL, reset_digest_expires_at = NULL,
      reset_token = NULL, reset_token_expires_at = NULL
    WHERE id = NEW.account_id;
END//

CREATE TRIGGER auth_staff_approval_delete AFTER DELETE ON auth_staff_approval
FOR EACH ROW
BEGIN
  UPDATE users SET credential_version = credential_version + 1, account_row_version = account_row_version + 1,
      reset_token_digest = NULL, reset_digest_expires_at = NULL,
      reset_token = NULL, reset_token_expires_at = NULL
    WHERE id = OLD.account_id;
END//

CREATE TRIGGER auth_staff_approval_immutable BEFORE UPDATE ON auth_staff_approval
FOR EACH ROW
BEGIN
  IF NEW.account_id <> OLD.account_id THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Change approval through insertion or removal';
  END IF;
END//
DELIMITER ;

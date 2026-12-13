CREATE TABLE auth_legacy_recovery_barrier (
  account_id BIGINT PRIMARY KEY,
  cleared_at DATETIME(3) NOT NULL,
  CONSTRAINT fk_legacy_barrier_account FOREIGN KEY (account_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;

ALTER TABLE auth_migration_baseline
  ADD CONSTRAINT fk_baseline_recovery_barrier FOREIGN KEY (account_id) REFERENCES auth_legacy_recovery_barrier(account_id);

DELIMITER //
CREATE TRIGGER auth_identity_cutover_once BEFORE UPDATE ON auth_identity_cutover
FOR EACH ROW
BEGIN
  IF OLD.enforcement_at IS NOT NULL AND NOT (NEW.enforcement_at <=> OLD.enforcement_at) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Identity enforcement cannot be reverted';
  END IF;
END//
DELIMITER ;

DELIMITER //
CREATE TRIGGER auth_legacy_grant_clearance BEFORE INSERT ON auth_legacy_recovery_barrier
FOR EACH ROW
BEGIN
  IF NOT EXISTS (
      SELECT 1 FROM users u JOIN auth_identity_cutover c ON c.id = 1
      WHERE u.id = NEW.account_id AND c.enforcement_at <= NEW.cleared_at
        AND NEW.cleared_at <= UTC_TIMESTAMP(3)
        AND u.reset_token IS NULL AND u.reset_token_expires_at IS NULL
        AND u.reset_token_digest IS NULL AND u.reset_digest_expires_at IS NULL
      FOR SHARE OF u
  ) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Clear legacy recovery grants after cutoff before recording the barrier';
  END IF;
END//

CREATE TRIGGER auth_legacy_baseline_capture BEFORE INSERT ON auth_migration_baseline
FOR EACH ROW
BEGIN
  IF NEW.completed_at IS NOT NULL OR NOT EXISTS (
      SELECT 1 FROM users u JOIN auth_legacy_recovery_barrier r ON r.account_id = u.id
      WHERE u.id = NEW.account_id AND u.sign_in_email = NEW.email AND u.credential_version = NEW.baseline_version
        AND r.cleared_at <= NEW.captured_at AND NEW.captured_at <= UTC_TIMESTAMP(3)
        AND u.identity_hold = FALSE AND u.email_verified_at IS NULL
        AND u.auth_provider = 'LOCAL' AND u.role = 'STUDENT' AND u.status = 'ACTIVE'
        AND u.reset_token IS NULL AND u.reset_token_expires_at IS NULL
        AND u.reset_token_digest IS NULL AND u.reset_digest_expires_at IS NULL
      FOR SHARE OF u
  ) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Legacy baseline must match a held account with a completed recovery barrier';
  END IF;
END//

CREATE TRIGGER auth_legacy_baseline_immutable BEFORE UPDATE ON auth_migration_baseline
FOR EACH ROW
BEGIN
  IF NEW.account_id <> OLD.account_id OR NEW.email <> OLD.email OR NEW.baseline_version <> OLD.baseline_version
      OR NEW.captured_at <> OLD.captured_at
      OR BINARY NEW.provenance_reference <> BINARY OLD.provenance_reference
      OR (OLD.completed_at IS NOT NULL AND NOT (NEW.completed_at <=> OLD.completed_at))
      OR (NEW.completed_at IS NOT NULL AND NEW.completed_at < OLD.captured_at) THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Legacy credential baselines are immutable';
  END IF;
END//

CREATE TRIGGER auth_identity_cutover_keep_marker BEFORE DELETE ON auth_identity_cutover
FOR EACH ROW
BEGIN
  SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'The identity cutover marker cannot be deleted';
END//
DELIMITER ;

CREATE TABLE user_public_ids (
  user_id BIGINT NOT NULL PRIMARY KEY,
  public_id BINARY(10) NOT NULL,
  CONSTRAINT uk_user_public_id UNIQUE (public_id),
  CONSTRAINT fk_user_public_id_account FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE=InnoDB;

DELIMITER //
CREATE TRIGGER user_public_id_immutable BEFORE UPDATE ON user_public_ids FOR EACH ROW
BEGIN
  IF NEW.user_id <> OLD.user_id OR NEW.public_id <> OLD.public_id THEN
    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'UniMateLK IDs cannot change';
  END IF;
END//

CREATE TRIGGER issue_user_public_id AFTER INSERT ON users FOR EACH ROW
BEGIN
  DECLARE duplicate_id BOOLEAN DEFAULT FALSE;
  DECLARE attempts INT DEFAULT 0;
  DECLARE CONTINUE HANDLER FOR 1062 SET duplicate_id = TRUE;
  IF NEW.status <> 'DELETED' THEN
    issue_id: LOOP
      SET duplicate_id = FALSE;
      INSERT INTO user_public_ids (user_id, public_id) VALUES (NEW.id, RANDOM_BYTES(10));
      IF NOT duplicate_id THEN
        LEAVE issue_id;
      END IF;
      SET attempts = attempts + 1;
      IF attempts = 8 THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Could not assign a unique UniMateLK ID';
      END IF;
    END LOOP;
  END IF;
END//
DELIMITER ;

-- Apply with account writers drained. This statement either backfills the eligible
-- accounts or fails atomically on a collision. It never replaces an issued ID.
INSERT INTO user_public_ids (user_id, public_id)
SELECT u.id, RANDOM_BYTES(10)
FROM users u LEFT JOIN user_public_ids existing ON existing.user_id = u.id
WHERE u.status <> 'DELETED' AND existing.user_id IS NULL;

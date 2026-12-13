-- Preserve original mailboxes. The old unique index remains for compatibility.
-- The canonical index deliberately uses a case-sensitive NO PAD Unicode collation.
-- An index collision aborts this atomic ALTER. No account is selected as the winner.
ALTER TABLE users
  ADD COLUMN sign_in_email VARCHAR(320) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin
    GENERATED ALWAYS AS (LOWER(REGEXP_REPLACE(email, '^[[:space:][:cntrl:]]+|[[:space:][:cntrl:]]+$', ''))) STORED,
  ADD CONSTRAINT uk_users_sign_in_email UNIQUE (sign_in_email),
  ADD COLUMN identity_hold BOOLEAN GENERATED ALWAYS AS (
    (LENGTH(sign_in_email) <= 254 AND LOCATE('@', sign_in_email) BETWEEN 2 AND 65
      AND NOT REGEXP_LIKE(email, '[^ -~]', 'c')
      AND REGEXP_LIKE(sign_in_email,
        '^[a-z0-9!#$%&''*+/=?^_`{|}~-]+([.][a-z0-9!#$%&''*+/=?^_`{|}~-]+)*@[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?([.][a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*$', 'c')
      AND role IN ('STUDENT', 'ADMIN') AND status IN ('ACTIVE', 'TEMP_BLOCKED', 'BANNED')
      AND ((auth_provider = 'LOCAL' AND password_hash IS NOT NULL AND google_issuer IS NULL AND google_subject IS NULL)
        OR (auth_provider = 'GOOGLE' AND password_hash IS NULL AND google_issuer = 'https://accounts.google.com'
          AND google_subject IS NOT NULL AND LENGTH(google_subject) > 0))) IS NOT TRUE
  ) STORED,
  ADD COLUMN verified_email VARCHAR(320) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL,
  ADD COLUMN email_verified_at DATETIME(3) NULL,
  ADD COLUMN email_verification_method VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NULL,
  ADD CONSTRAINT ck_users_verification_binding CHECK (
    (verified_email IS NULL AND email_verified_at IS NULL AND email_verification_method IS NULL)
    OR (verified_email IS NOT NULL AND verified_email = sign_in_email AND email_verified_at IS NOT NULL
      AND email_verification_method IS NOT NULL AND email_verification_method = 'MAILBOX'));

CREATE TABLE auth_identity_cutover (
  id INT PRIMARY KEY CHECK (id = 1),
  enforcement_at DATETIME(3) NULL
) ENGINE=InnoDB;

INSERT INTO auth_identity_cutover (id) VALUES (1);

CREATE TABLE auth_mail_admission (
  id INT PRIMARY KEY CHECK (id = 1)
) ENGINE=InnoDB;

INSERT INTO auth_mail_admission (id) VALUES (1);

CREATE TABLE auth_verification_address (
  email VARCHAR(320) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin PRIMARY KEY,
  last_issued_at DATETIME(3) NULL,
  INDEX ix_verification_address_last_issued (last_issued_at)
) ENGINE=InnoDB;

CREATE TABLE auth_verification_family (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  email VARCHAR(320) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  purpose VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  account_id BIGINT NULL,
  baseline_version BIGINT NULL,
  completed_at DATETIME(3) NULL,
  UNIQUE KEY uk_verification_family (email, purpose),
  CONSTRAINT fk_verification_family_address FOREIGN KEY (email) REFERENCES auth_verification_address(email) ON DELETE CASCADE,
  CONSTRAINT fk_verification_family_account FOREIGN KEY (account_id) REFERENCES users(id) ON DELETE CASCADE,
  CONSTRAINT ck_verification_family_purpose CHECK (
    (purpose = 'ENROLL' AND account_id IS NULL AND baseline_version IS NULL)
    OR (purpose = 'MIGRATE' AND account_id IS NOT NULL AND baseline_version IS NOT NULL))
) ENGINE=InnoDB;

CREATE TABLE auth_verification_challenge (
  digest BINARY(32) PRIMARY KEY,
  family_id BIGINT NOT NULL,
  slot TINYINT UNSIGNED NOT NULL CHECK (slot BETWEEN 1 AND 4),
  issued_at DATETIME(3) NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  consumed_at DATETIME(3) NULL,
  UNIQUE KEY uk_verification_family_slot (family_id, slot),
  CONSTRAINT fk_verification_challenge_family FOREIGN KEY (family_id) REFERENCES auth_verification_family(id) ON DELETE CASCADE,
  CONSTRAINT ck_verification_challenge_expiry CHECK (expires_at = issued_at + INTERVAL 24 HOUR)
) ENGINE=InnoDB;

CREATE TABLE auth_migration_baseline (
  account_id BIGINT PRIMARY KEY,
  email VARCHAR(320) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  baseline_version BIGINT NOT NULL,
  captured_at DATETIME(3) NOT NULL,
  provenance_reference VARCHAR(200) NOT NULL,
  completed_at DATETIME(3) NULL,
  CONSTRAINT fk_migration_baseline_account FOREIGN KEY (account_id) REFERENCES users(id) ON DELETE CASCADE,
  CONSTRAINT ck_migration_provenance_reference CHECK (CHAR_LENGTH(TRIM(provenance_reference)) > 0)
) ENGINE=InnoDB;

CREATE TABLE auth_migration_proof (
  account_id BIGINT NOT NULL,
  slot TINYINT UNSIGNED NOT NULL CHECK (slot BETWEEN 1 AND 4),
  browser_digest BINARY(32) NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  PRIMARY KEY (account_id, slot),
  UNIQUE KEY uk_migration_browser (account_id, browser_digest),
  CONSTRAINT fk_migration_proof_baseline FOREIGN KEY (account_id) REFERENCES auth_migration_baseline(account_id) ON DELETE CASCADE
) ENGINE=InnoDB;

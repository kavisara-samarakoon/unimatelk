CREATE TABLE auth_email_change_intent (
  account_id BIGINT NOT NULL PRIMARY KEY,
  old_email VARCHAR(320) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  new_email VARCHAR(320) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
  credential_version BIGINT NOT NULL,
  issued_account_row_version BIGINT NOT NULL,
  token_digest BINARY(32) NOT NULL,
  issued_at DATETIME(3) NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  consumed_at DATETIME(3) NULL,
  cancelled_at DATETIME(3) NULL,
  UNIQUE KEY uk_email_change_digest (token_digest),
  KEY ix_email_change_expiry (expires_at),
  CONSTRAINT fk_email_change_account
    FOREIGN KEY (account_id) REFERENCES users(id) ON DELETE CASCADE,
  CONSTRAINT ck_email_change_addresses CHECK (old_email <> new_email),
  CONSTRAINT ck_email_change_versions
    CHECK (credential_version >= 0 AND issued_account_row_version >= 0),
  CONSTRAINT ck_email_change_expiry
    CHECK (expires_at > issued_at AND expires_at <= issued_at + INTERVAL 24 HOUR),
  CONSTRAINT ck_email_change_consumption
    CHECK (consumed_at IS NULL OR
      (cancelled_at IS NULL AND consumed_at >= issued_at AND consumed_at < expires_at)),
  CONSTRAINT ck_email_change_cancellation
    CHECK (cancelled_at IS NULL OR cancelled_at >= issued_at)
) ENGINE=InnoDB;

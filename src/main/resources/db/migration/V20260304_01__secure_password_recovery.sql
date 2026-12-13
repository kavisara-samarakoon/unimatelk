-- Retire plaintext tokens without rewriting password hashes or deleting accounts.
ALTER TABLE users
    ADD COLUMN reset_token_digest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN reset_digest_expires_at DATETIME(3) NULL,
    ADD COLUMN credential_version BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN credentials_changed_at DATETIME(3) NULL,
    ADD COLUMN account_row_version BIGINT NOT NULL DEFAULT 0,
    ADD CONSTRAINT uk_users_reset_token_digest UNIQUE (reset_token_digest);

UPDATE users SET reset_token = NULL, reset_token_expires_at = NULL
WHERE reset_token IS NOT NULL OR reset_token_expires_at IS NOT NULL;

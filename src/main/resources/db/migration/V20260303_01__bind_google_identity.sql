-- MySQL 8.4. Existing accounts keep NULL bindings and are never linked by email.
ALTER TABLE users
    ADD COLUMN google_issuer VARCHAR(64) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL,
    ADD COLUMN google_subject VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NULL,
    ADD CONSTRAINT chk_users_google_identity_pair CHECK (
        (google_issuer IS NULL AND google_subject IS NULL)
        OR (google_issuer IS NOT NULL AND google_subject IS NOT NULL AND auth_provider = 'GOOGLE')
    ),
    ADD CONSTRAINT uk_users_google_identity UNIQUE (google_issuer, google_subject);

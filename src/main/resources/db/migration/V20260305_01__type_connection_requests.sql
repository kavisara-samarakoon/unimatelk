ALTER TABLE match_requests
    ADD COLUMN purpose VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD CONSTRAINT chk_match_request_purpose
        CHECK (purpose IS NULL OR CAST(purpose AS BINARY) IN ('ROOMMATE', 'SOCIAL')),
    ADD UNIQUE KEY uk_match_from_to_purpose (from_user_id, to_user_id, purpose);

ALTER TABLE match_requests DROP INDEX uk_match_from_to;

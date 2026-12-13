-- DBA-only delta for the F04 disposable identities after V20261213_04.
GRANT SELECT (`id`, `recipient_id`, `peer_id`, `request_id`, `kind`, `created_at`, `read_at`, `retired_at`),
    INSERT (`event_key`, `recipient_id`, `peer_id`, `request_id`, `kind`),
    UPDATE (`read_at`, `retired_at`), DELETE
ON `unimatelk_c3_disposable`.`user_notification` TO 'f04c3_runtime'@'127.0.0.1';

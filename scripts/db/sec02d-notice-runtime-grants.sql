-- DBA-only delta for the F04 disposable identities after V20261213_03.
GRANT SELECT (`event_key`, `template`, `destination`, `key_version`, `state`, `attempts`,
    `expires_at`, `available_at`, `lease_id`, `lease_until`),
    INSERT (`event_key`, `template`, `destination`, `key_version`, `expires_at`),
    UPDATE (`destination`, `key_version`, `state`, `attempts`, `available_at`, `lease_id`,
    `lease_until`, `completed_at`, `result`)
ON `unimatelk_c3_disposable`.`security_notice_outbox` TO 'f04c3_runtime'@'127.0.0.1';

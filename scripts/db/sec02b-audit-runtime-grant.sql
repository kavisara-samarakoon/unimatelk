-- DBA-only delta for the qualified disposable F04 runtime identity.
-- Apply after V20261213_01. Existing F04 grants remain the baseline.
GRANT INSERT (`event_id`, `correlation_id`, `actor_kind`, `actor_id`, `target_kind`,
    `target_id`, `subject_account_id`, `action`, `outcome`, `from_state`, `to_state`, `reason_code`)
ON `unimatelk_c3_disposable`.`privileged_audit_event` TO 'f04c3_runtime'@'127.0.0.1';

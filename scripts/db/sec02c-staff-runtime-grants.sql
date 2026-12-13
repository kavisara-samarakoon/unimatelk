-- DBA-only delta for the documented F04 disposable identities after V20261213_02.
GRANT SELECT (`id`, `account_id`, `credential_version`, `authorization_digest`, `expires_at`,
    `consumed_at`, `operator_verified_at`, `revoked_at`), UPDATE (`consumed_at`)
ON `unimatelk_c3_disposable`.`staff_mfa_enrollment` TO 'f04c3_runtime'@'127.0.0.1';

GRANT SELECT (`credential_id`, `account_id`, `enrollment_id`, `public_key`, `aaguid`, `signature_count`,
    `backup_eligible`, `backed_up`, `created_at`, `revoked_at`),
    INSERT (`credential_id`, `account_id`, `enrollment_id`, `public_key`, `aaguid`, `signature_count`,
    `backup_eligible`, `backed_up`),
    UPDATE (`signature_count`, `backed_up`, `last_verified_at`, `revoked_at`)
ON `unimatelk_c3_disposable`.`staff_webauthn_credential` TO 'f04c3_runtime'@'127.0.0.1';

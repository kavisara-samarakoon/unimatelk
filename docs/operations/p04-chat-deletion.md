# P04 chat deletion and evidence retention

The deletion window ends exactly 15 minutes after the persisted MySQL send timestamp. The sender's request must reach the server-side check before that instant. Authorization, locking, redaction and retention are handled within the existing chat transaction. Browser clocks only determine whether the action is shown.

Delete for me persists a viewer-specific hide. The peer retains their ordinary copy. If both participants hide it, only a restricted copy remains, with a 60-day deadline from the second hide. A successful Delete for everyone starts the same 60-day period at global removal. Replies keep the original ID and show an unavailable quote when their viewer cannot read the original.

Retained attachment files stay in private upload storage. Serving requires a live, viewer-visible message reference. The expiry worker checks remaining references, deletes recoverable files in bounded batches and retries filesystem failures. It clears expired text even if a file removal needs a retry. Restored backups must remain protected and resume the normal expiry process before serving. The application cannot recall copies that a recipient downloaded before deletion.

## Required decisions before production

The existing staff roles can review reports and restriction cases. Existing reenrollment holds preserve identity restrictions. These controls do not authorize retained-message retrieval or message-evidence holds. No retrieval or hold endpoint is enabled.

Owner approval is required for the named access authority, case scope, independent review and release authority for holds, case review interval, and audit and backup handling. Treat production activation as blocked until the required access and hold policy is implemented and qualified.

## Compatibility and privileges

Apply the two additive upgrade migrations before starting the matching backend and frontend. The migrations preserve existing message rows and leave the first-install history intact. Keep the existing UTC database-session configuration. Review the exact runtime privilege delta on a disposable clone before production:

- Add message INSERT on `reply_to_message_id` and UPDATE on `type`, `content`, `attachment_url` and `reply_to_message_id`.
- Add chat-member UPDATE on `message_revision`.
- Allow scoped reads and inserts for `chat_message_hides`.
- Allow retention inserts, metadata SELECT on `message_id`, `room_id`, `attachment_url`, `expires_at` and `retry_after`, UPDATE on `original_content` and `retry_after`, and DELETE for the expiry worker. Serving queries never select retained text.

For binary rollback, retain the additive tables and all tombstones. Never copy retained originals back to serving rows. An earlier binary lacks viewer-specific hiding. Before restoring an older binary, keep chat history and attachment ingress unavailable until the serving boundary honors hides again. A production rollback that can serve existing chat after deletion requires a compatible binary.

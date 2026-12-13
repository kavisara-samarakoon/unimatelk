# Essential notifications and submission limits

The inbox records incoming roommate and social requests, reopens, accepts and explicit declines. Withdrawn and replaced requests retire pending items. Closure deletes inbox rows owned by or referring to the closed account. Reused request IDs have distinct transition keys, and no-op submissions produce no new row. Report resolution produces a generic receipt for the reporter. Restrictions and restoration produce generic account notices. The security outbox remains the delivery path when restriction prevents workspace access.

The API returns a cursor, the authorized unread count and generic items. The browser links to the existing Requests and Privacy & safety views. It receives no peer, report or moderation identifiers and no private notes. Items involving a peer require current account availability and no block in either direction. Pending roommate notices also depend on both accounts' current roommate availability and eligible declared genders. The account lock protects the read action from concurrent closure and block changes. Repeating a read of a visible row leaves the original read timestamp intact. Chat messages and chat unread state remain in the message system.

The workspace header has an accessible unread indicator. The mobile dock's existing You menu opens the inbox without adding another dock slot. The inbox refreshes on entry, focus and relevant writes. It uses cursor pagination and preserves read state across sessions.

## Submission budgets

Both report routes call the same actor-wide limit before inserting a new report. The shared roommate and social request service limits actual new and reopened requests across all targets. Existing duplicate or already-pending actions do not consume another slot. Defaults are 20 requests per ten minutes and eight reports per hour per actor, using the repository's bounded fixed-window limiter. Each process has a 10,000-admission ceiling per window. The process-local limiter bounds cardinality and deliberately permits a window-boundary burst. A two-node deployment would allow each node's budget until production topology and budgets are approved. The report threshold and restoration policy remain unchanged.

Tune `app.abuse.requests-per-window`, `app.abuse.request-window-seconds`, `app.abuse.reports-per-window`, and `app.abuse.report-window-seconds` for the authorized environment. Focused local qualification uses four request admissions and two report admissions per actor to exercise the limits with small synthetic fixtures.

## Migration and retention

The one-shot transition `20261213.03` to `20261213.04` needs CREATE on `user_notification`, REFERENCES on `users`, and the existing scoped Flyway history grant. Run a zero-migration validation, revoke temporary grants and relock the migration principal. Apply [the notification runtime delta](../../scripts/db/sec02e-notification-runtime-grants.sql). Its table DELETE privilege supports transactional account-closure cleanup. The application has no bulk purge operation. Authorize the operational 90-day metadata purge separately using the retention index. List and count already exclude rows older than 90 days.

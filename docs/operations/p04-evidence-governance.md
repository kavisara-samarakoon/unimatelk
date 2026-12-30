# P04-FU01 moderation evidence governance

This is the governance extension to the [P04 deletion and retention design](p04-chat-deletion.md). Evidence routes default to disabled. Enabling them also requires enforcing identity mode. The control does not change ordinary chat, attachment, account, or moderation routes.

## Case custody and authority

A protected case operator provisions the exact case-to-message link and distributes the opaque evidence reference only to the appointed participants. Provisioning records the approving operator ID, approval time, and scope. A separate case grant names one account, one capability, and one expiry. The operator binds the grant to the account’s current credential version. A revoked, expired, or stale grant requires deliberate reapproval. The runtime cannot create grants or scope links. Existing operator procedures do not give operator accounts application evidence access.

| Authority | Case-scoped access |
| --- | --- |
| Reader | Read the retained original and download its private attachment for the assigned evidence reference. |
| Hold authorizer | Propose a hold, inspect its justification, or record one approval on a proposal submitted by another authorized account. |
| Hold reviewer | Inspect hold details, review an active or overdue hold, withdraw a pending proposal, or release a hold. The reviewer must be independent of the proposer and both approvals. |
| Audit overseer | Read the governance audit ledger through the protected audit database path. This principal has no retained-original, hold, scope, or grant privileges. |

Application authorities require a current, verified LOCAL staff account with durable approval, a fresh sensitive-action WebAuthn assertion, and the exact case grant. The MAIN_ADMIN role alone has no case authority. A human may have one capability per case. The operator roster must tie the proposer, two approving accounts, and independent reviewer to distinct people. Appoint the separate oversight principal explicitly.

## Supported private API

Use the existing authenticated session and provide CSRF for POST. Each path is relative to `/api/moderation/evidence/cases/{caseId}/items/{evidenceRef}`. The case operator supplies references through the protected case record. Requests cannot list or search retained originals.

| Method and suffix | Operation |
| --- | --- |
| GET with no suffix | Retained type, text, and attachment availability for a reader. |
| GET `/attachment` | No-store download after private image validation for a reader. |
| POST `/holds` | Propose a `LEGAL` or `SAFETY` hold with a bounded, documented `justification`. The returned hold ID identifies the exact evidence reference. |
| GET `/holds/{holdId}` | Hold state, dates, recorded justification and participants for a hold authorizer or reviewer. |
| POST `/holds/{holdId}/approve` | Record an approval. The second distinct vote activates the hold if the original remains eligible and the first vote’s authority is current. |
| POST `/holds/{holdId}/review` | Independent review. The next review is due 30 days from this decision. |
| POST `/holds/{holdId}/release` | Independent release of an active or overdue hold, or withdrawal of an outstanding proposal. |

An inactive assignment, wrong case, unavailable original, and unknown reference return the same unavailable response after session admission. A valid proposal does not pause the original expiry. Unapproved proposals expire at that deadline. An active hold blocks purge for its own item. After the original deadline a reader also needs a current active hold linked to the same case reference. A hold in another case is insufficient. Every overdue review is escalated once in the audit ledger and application diagnostics. An overdue hold remains protective, and after the original deadline access stays suspended until reviewed. Release resumes the original schedule. A hold retained beyond the original schedule should be monitored through the protected oversight path.

## Audit and expiry

Successful hold actions and disclosure initiation require an audit insert in the same transaction. An audit write failure rolls back the decision or withholds the content. Application authorization denials and failures are recorded separately so a business rollback does not erase the attempt. Requests rejected earlier by session or CSRF admission use the existing security boundary. The governance ledger stores database UTC timestamps, stable actor IDs, case, evidence reference, hold ID, action and outcome. It has no fields for original text, file bytes or case notes.

The retention worker rechecks active and overdue holds after taking the same retained-item lock as the hold workflow. Text and attachment purge keeps the original 60-day deadline, the live-reference check and bounded retries. The purge warning carries the retained message ID for protected diagnosis. Already downloaded copies cannot be recalled.

## Production approval and privileges

Use the additive governance migration after the accepted P04 upgrades and retain it on rollback. Keeping the API switch off leaves existing holds and expiry protection in force on a compatible binary. A rollback to pre-governance code must keep both evidence disclosure and the incompatible purge worker stopped while any holds remain outstanding.

Review the runtime privilege delta on a disposable copy before enabling access:

- Keep `chat_evidence_case_grant` and `chat_evidence_case_item` read-only for the runtime. Their protected provisioning authority remains out of the application.
- Allow runtime SELECT on `chat_evidence_hold`, INSERT on the proposal columns, and UPDATE on `state`, approval IDs and their timestamps, `activated_at`, `review_due_at` and `released_at`. Keep DELETE unavailable.
- Add the retained type and text columns to the runtime’s protected evidence-read queries.
- Allow runtime INSERT on `chat_evidence_audit` only for `actor_account_id`, `case_id`, `evidence_ref`, `hold_id`, `action`, and `outcome`. Keep timestamp assignment, read, update, delete and DDL unavailable. Grant the separate oversight principal SELECT on this ledger alone.
- Review backed-up evidence under the existing protected recovery procedure. Historical mutation is restricted by MySQL grants. A database owner or compromised append credential remains outside that guarantee.

Before activation, name the real custodians and approvers, verify their independent access and grant expiries, qualify the exact production grant delta, and assign a responder for overdue reviews and failed purges. Keep `app.moderation-evidence.enabled=false` until that approval.

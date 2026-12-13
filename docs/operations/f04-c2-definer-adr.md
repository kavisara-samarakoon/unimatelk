# Decision record for future trigger definers

**Proposed for future migrations. Adopt neither option without an approved release decision.** C2 preserves the existing definer account and proves the disposable ACC-C upgrade on that identity.

| Consideration | A. Temporarily unlock the established definer | B. Provision a new versioned definer |
|---|---|---|
| MySQL requirements | Unlock the exact account for a bounded runner session. Apply the minimum grant window. Its existing triggers continue to use the same identity while locked or unlocked. | With implicit DEFINER, the new creating account becomes the definer of new triggers. An explicit different DEFINER requires provider support and authority such as SET_ANY_DEFINER, which does not satisfy the independent trigger creation elevation check on qualified Oracle MySQL 8.4.13. |
| Operational complexity | Track one preexisting identity and its login window. Record temporary changes and relock. Verify adequate privileges for every trigger already bound to it before and after the window. | Create, audit and maintain another account and its exact column rights. Track which release owns each trigger and preserve existing definer accounts until their last object is retired or explicitly replaced. |
| Backup and promotion | Replay a stable identity with its lock state and grants. Test DDL replay and provisioning before promotion. | Provision every referenced user@host and validate each set of grants during restore and promotion. Include a release-to-definer map in recovery metadata. |
| Auditability | A single stable identity is easy to inventory. Correlate each window and its connection IDs to an independently signed release record. | A distinct identity makes release attribution clearer. Audit role inheritance, creation, lock, and retirement for each account. |
| Continuity and orphan risk | Existing trigger bodies maintain continuity. The operational risk is leaving the established account unlocked or its elevation active between releases. | Existing triggers keep their old account. Removing or renaming any still-bound account risks orphaned objects. A migration that changes existing ownership needs independent design and approval. |

Use A as the starting proposal when a future release can preserve the exact account and the provider supports the window. Consider B when provider policy or release isolation justifies separate identities. In both cases keep application credentials separate, retain only the verified execution grants after the window, and rehearse restore and promotion before production. [MySQL definer access and orphan controls](https://dev.mysql.com/doc/refman/8.4/en/stored-objects-security.html) · [MySQL account locking](https://dev.mysql.com/doc/refman/8.4/en/account-locking.html)


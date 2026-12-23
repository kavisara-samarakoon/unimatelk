# Release migration admission contract

FU01 supplies a Linux AMD64 one-shot supervisor and a Java release client. I02 must supply an independently reviewed evidence verifier, custody provisioning, an authenticated DBA reservation publisher, the database fence, and authoritative closure. The repository supplies no verifier executable, installer, credential provisioning, or operational grant commands.

## Authority and custody

| Actor | Responsibility |
|---|---|
| Owner | Authenticate and approve a specific phase, target and recovery point. |
| Independent reviewer | Verify the phase policy, checkpoint, exact target epoch, recovery point, and the artifact and launcher evidence. |
| DBA authority | Verify the exact grants, account lifetime and writer fence. Publish one reservation under protected custody after reconciling the prior attempt. |
| Root supervisor | Authenticate the verifier, JDK, launcher profile, JAR, hosts and trust bytes. Durably claim one reservation and supervise exactly one JVM. |
| Runner identity | Check the kernel-authenticated supervisor connection, validate the database and history, and write observation evidence. |
| Independent DBA closure authority | Fence new logins and launches, identify and drain database sessions, revoke and verify closure, reconcile the checkpoint and preserve the closure receipt. |

Trusted components include host root, the host OS and Python runtime, protected filesystems and their durability semantics, verified time, the approved I02 verifier, and the independently operated DBA fence. Keep the runner UID dedicated, without interactive login, sudo or other workload credentials. The runner's writes are limited to its evidence and approved database rights. Protect the state against ACL, mount, namespace and storage configurations that would bypass owner and mode checks. Qualify the runtime and installer separately.

## Protected layout and invocation

The installed launcher and the CPython 3.11+ runtime must be protected and verified before interpreting the supervisor. The privileged operator invokes an absolute protected interpreter with `-I -S`, an absolute protected copy of `launch.py`, no positional arguments, and an empty ambient environment. Root launches with an already sanitized host context to exclude native loader hooks before Python starts. The supervisor invokes the verified Java executable by absolute path, without a shell. It sets only `LANG=C`, `LC_ALL=C`, and `TZ=UTC`.

Under `/var/lib/unimatelk-release`, provision immutable root-owned protected ancestry and the following objects. Read access is limited to the named consumers. The root supervisor also reads all objects needed by Java.

| Path | Custody and use |
|---|---|
| `launcher.json` | Root, readable by the runner. Binds numeric dedicated UID/GID, absolute JDK home and tree digest, absolute I02 verifier executable and its SHA-256. |
| `operation.json` | Root, readable by the runner. The sole active reservation and authority generation. Publish with a durable atomic rename. |
| `attempts/<attemptId>/` | Root and immutable for the attempt. Contains `approval.json`, `target.json`, `release.jar`, `hosts`, `trust.p12` readable by the runner, and `password` root-only mode 0600. |
| `work/` | Root, empty, readable and searchable by the runner. Fixed cwd, Java home-directory property and temporary directory. Test the effects of the read-only temp directory with the exact JVM and JDBC stack. |
| `launch.lock` | Stable root-owned inode. Exclusive supervisor lock from verification through child exit. The publisher and closure authority use this same inode. |
| `ledger-id`, `ledger` | Private to root. Independently enrolled ledger UUID and local append-only consumption ledger. |
| `supervisor.sock` | Root creates a filesystem Unix stream socket under protected ancestry for one supervised execution. An existing socket blocks launch until independent reconciliation. |
| `evidence/` | Mode 0700, dedicated runner UID, under protected parent. Runner-owned records can be lost or rolled back. |

The second pre-enrolled ledger is `/var/lib/unimatelk-admission-audit/ledger`. Independent launcher custodians enroll the exact profile SHA-256 plus newline in `/var/lib/unimatelk-admission-audit/launcher-profile.sha256`. The reservation publisher cannot enroll or replace that pin. Keep both ledgers outside database restore scope under separate retention and recoverability controls. Maintain independently retained receipts under DBA audit custody. Loss, regeneration, rollback of both protected ledgers, or an unavailable independent receipt inventory requires a fence and independent reconciliation before launch. Runner-owned observations cannot rebuild or authorize consumption state. Each launcher read is bounded. Ledger capacity exhaustion blocks launches until a separately qualified custody migration preserves all consumed IDs and receipts.

Root verifies the complete JDK tree against `jdkTreeSha256`. The canonical input is the ASCII-sorted list of all descendants, one line each as `relative/path<TAB>four-digit-octal-POSIX-mode<TAB>digest-or-directory<LF>`. Regular files use lowercase SHA-256 and directories use the literal `directory`. Use a protected Java 25 installation without symlinks, unsafe modes, aliased regular files or unapproved native dependencies. The tree digest pins the distribution and build. Root compares the whole JAR SHA-256, verifies the protected hosts and trust bytes, and then launches with a fixed classpath containing just that JAR, Boot `PropertiesLauncher`, and `com.unimatelk.migration.ReleaseMigrationRunner` as the only release main. The working directory must be empty. No caller-supplied JVM options, classpath or environment reach Java. The approved JAR includes its nested libraries and embedded configuration. The profile and its independent pin must stay fixed during every admitted execution.

The child runs as the admitted UID and GID with supplementary groups cleared, no new privileges, attach disabled, fatal error output suppressed, and core dumps disabled by the JVM and the OS resource limit. The launcher requires Yama scope 2 or 3. Establish the host's equivalent restrictions on diagnostics, PID and filesystem namespaces, inherited stdio, process monitoring, core handlers and privileged debuggers. The Java loader checks add defense after startup. Full Linux qualification includes the actual host kernel, CPython privilege drop and parent-death semantics, exact JDK and Boot loader.

## Reservation and external verification

`launcher.json` is strict JSON with numeric `formatVersion` 1 and string fields `runnerUid`, `runnerGid`, `javaHome`, `jdkTreeSha256`, `verifier`, and `verifierSha256`. `operation.json` is strict JSON with numeric `formatVersion` 1 and the following strings. The frozen approval and enrollment remain strict versioned JSON, with `targetEpoch` additionally required in enrollment.

- `state` must be `RESERVED`. `attemptId` is a canonical nonzero UUID. `generation` is a strictly increasing positive decimal sequence for claimed attempts.
- `approvalSha256`, `enrollmentSha256`, `artifactSha256`, `migrationsSha256`, `trustSha256`, `hostsSha256`, and `launcherSha256` are lowercase SHA-256 digests over the exact approved bytes. The migration digest identifies the pinned ordered raw-byte manifest.
- `current` and `target` are explicit ordered phase checkpoints. `issuedAt`, `admittedAt`, and `expiresAt` use whole-second canonical UTC with a `Z` suffix.
- `ownerAuthorization`, `independentReview`, `phasePolicy`, `checkpointVerification`, `targetReference`, `targetEpoch`, `admissionFence`, `launcherQualification`, and `recoveryPoint` identify the corresponding scoped, authenticated evidence. `previousClosure` is the latest independent closure receipt digest or `genesis` for a newly enrolled and independently confirmed first attempt.

The supervisor sends the **exact reservation bytes** on stdin to the protected, digest-pinned I02 verifier. It expects exit 0 and exactly the canonical JSON line produced by Python `json.dumps(value, sort_keys=True, separators=(",", ":")) + "\\n"` for this response shape.

```json
{"authoritySha256":"<sha256 of stdin>","formatVersion":1,"verified":["admissionFence","checkpointVerification","independentReview","launcherQualification","ownerAuthorization","phasePolicy","previousClosure","recoveryPoint","targetEpoch","targetReference"]}
```

I02 must resolve each reference against authoritative sources, verify provenance, contents, freshness, current applicability and scope, and bind its findings to the attempt, enrolled DB process epoch, phase, checkpoints, custody, artifact, privileges and fence, recovery point, and prior closure. It must decline ambiguous or unavailable evidence. The response is an assertion by the independently qualified verifier. Syntax, a protected path or a successful exit alone cannot establish those facts. An absent verifier, failed verifier, wrong executable digest, unexpected response or authority digest prevents launch. Synthetic harnesses call isolated helpers outside the production entry point.

Publish the immutable inputs first. Close and reconcile the prior operation and preserve its receipt. Publish the reserved generation last, under the stable lock, with the writer fence established. Authority invalidation can remove the active reservation or replace it atomically with a denied state while the supervisor holds the lock. Enforce the independent login/writer fence and reconcile in-flight SQL as part of invalidation. Do not publish a replacement reservation, modify any live generation input or replace the lock inode while an attempt is unresolved. Boot or storage recovery requires reconciliation before issuing any new reservation.

## Durable claim and handoff

Each pre-existing ledger starts with canonical JSON for `{"formatVersion":1,"ledgerId":"<enrolled UUID>"}`. Subsequent canonical JSON lines use a `previous` digest over the previous line including the newline. The launcher appends one `CLAIMED` event containing `attemptId`, `generation`, `authoritySha256`, `claimId` and `previous` to each ledger under the lock. It flushes and syncs both copies and confirms the exact appended bytes before starting a child. A partial write, copy disagreement, duplicate attempt ID, missing state or unresolved previous claim halts admission. Independent closure appends a `CLOSED` event with the active `attemptId`, `claimId`, `closureSha256`, and `previous`. Closure owns the same stable lock and independently retains the authenticated receipt and consumed IDs. FU01 supplies the closure record format and reader. I02 owns receipt issuance and append.

The supervisor checks the child's kernel-reported Unix socket PID, UID and GID against the single descendant it just exec'd. Java checks the peer's kernel-reported root principal on the protected socket. Initial handoff sends the exact authority digest and claim ID plus the password to that authenticated peer. The channel stays open for synchronous checks. Closing it ends admission. The claim ID and public attempt arguments confer no reusable capability. A direct Java invocation outside the supervisor cannot acquire the channel or receive the password. A failed exec, child crash, termination, disconnect, deleted evidence or DB restore does not reopen the attempt. A stale socket or uncertain ledger requires independent reconciliation. [OpenJDK peer credentials](https://cr.openjdk.org/~hannesw/8344301/api.05/jdk.net/jdk/net/ExtendedSocketOptions.html) · [Linux Unix sockets](https://man7.org/linux/man-pages/man7/unix.7.html)

A compromised credential holder could keep the password in memory or copy it and use another database client. Use a fresh narrowly scoped login, enforce DB-local session containment and network/account fences, prevent other workloads under the UID, and verify expiry, revocation and connection drain from independent authority. The Java boundary controls admission to this migration command. MySQL can continue executing DDL after local interruption, expiry or invalidation.

## Execution and closure

The supervisor checks ordered issue, admission and expiry timestamps against trusted UTC and starts the monotonic budget before either ledger is written. The admitted window is capped at ten minutes. The budget cannot increase on wall rollback, and regressions exceeding 250 ms relative to the highest observed wall value are refused. A backwards monotonic reading is refused. The time source, skew, boot epoch and suspend/failure behavior require environment qualification. Raw monotonic readings are process-local. The supervisor stops authorizing new work after deadline or invalidation and can kill its child. Independent DBA observes and reconciles server-side outcomes.

Java pins the reservation SHA-256, checks immutable approval, enrollment, trust, host mapping and launcher profile bytes, and checks JAR identity against its opened-generation snapshot. Whole-JAR SHA-256 is validated before exec and again before JDBC; trusted publication forbids in-place changes. Java checks the supervisor at startup, before and after connection establishment/target validation, before Flyway, at each callback and after durable evidence writes. Root reconfirms the active authority, claimed ledger and deadline at each protocol check. Remaining check-to-use windows and already executing SQL require the independent fence.

I02 must pre-create the exact pinned Flyway InnoDB history table with ten columns, rank primary key, success index and no extra behavior. Java compares each ordered raw prefix with the logical successful prefix, then reads plain history followed by the locking read at pre-DDL admission. It rereads locked history after durable per-version evidence. Pinned Flyway inserts the history row after its after-each callback. FU01 bounds each invocation to one approved version, validates the inserted row and captures its ten fields before admitting a successor. Same-target validation never enters Flyway migrate. I02 independently verifies the schema, history definition, checkpoint, writer exclusion, exact grants and application invariants. This covers the potential for Flyway to recreate a concurrently removed history table before the per-version callback.

Execution records contain attempt ID, authority digest, claim ID, generation and target epoch, plus connection ID at per-SQL admission. Use fixed rejection codes and independently correlate all database sessions. Partial or missing evidence is uncertainty. A successful exit and a `CLOSURE_PENDING` runner record require independent session quiescence, privilege closure and checkpoint reconciliation before the DBA authority records CLOSED.

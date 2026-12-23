"""Release checkpoint catalog. The immutable migration resources remain the SQL authority."""

from dataclasses import dataclass
import re
from zipfile import ZipFile
import zlib

from launch import MIGRATIONS, require, sha


@dataclass(frozen=True)
class Checkpoint:
    script: str
    change: str
    tables: tuple = ()
    prospective: str = ""


CHECKPOINTS = (
    Checkpoint("V1__init.sql", "Initial users, profile, preferences, matching, chat and moderation tables",
               ("users", "profiles", "preferences", "match_requests", "chat_rooms", "chat_members",
                "messages", "blocks", "reports", "moderation_cases")),
    Checkpoint("V2__reports.sql", "Conditional reports creation. V1's managed definition must survive",
               prospective="prove-existing-reports-unchanged"),
    Checkpoint("V3__local_auth.sql", "Password/provider and legacy reset fields and reset index",
               prospective="prove-existing-users-provider-default"),
    Checkpoint("V4__fix_reports_schema.sql", "Conditional reports columns and indexes. No new foreign key",
               prospective="prove-existing-reports-preserved"),
    Checkpoint("V20260301_01__profiles_add_faculty_and_photos.sql", "Faculty, photo and contact visibility columns",
               prospective="prove-profile-values-preserved"),
    Checkpoint("V20260302_01__ensure_profile_schema.sql", "Conditional fallback. Prior cover path remains VARCHAR(255)",
               prospective="prove-conditional-profile-no-op"),
    Checkpoint("V20260303_01__bind_google_identity.sql", "Nullable, paired, unique Google issuer and subject",
               prospective="prove-existing-google-bindings-absent"),
    Checkpoint("V20260304_01__secure_password_recovery.sql", "Digest, expiry, version fields, unique digest",
               prospective="prove-legacy-reset-cleared"),
    Checkpoint("V20260305_01__type_connection_requests.sql", "Purpose CHECK and three-column unique key replace old key",
               prospective="prove-existing-request-purpose-null"),
    Checkpoint("V20260306_01__extend_profile_contacts.sql", "Three nullable contact fields and three false share flags",
               prospective="prove-existing-profile-contact-defaults"),
    Checkpoint("V20260307_01__chat_message_reads.sql", "Cascading read edges and unread-at-cutover backfill",
               ("chat_message_reads",), "prove-cutover-chat-read-edges"),
    Checkpoint("V20261210_01__identity_foundation.sql", "Canonical identity, verification and migration state",
               ("auth_identity_cutover", "auth_mail_admission", "auth_verification_address",
                "auth_verification_family", "auth_verification_challenge", "auth_migration_baseline",
                "auth_migration_proof"), "prove-identity-foundation-and-singletons"),
    Checkpoint("V20261210_02__legacy_recovery_barrier.sql", "Barrier table, baseline FK and cutover UPDATE trigger",
               ("auth_legacy_recovery_barrier",), "prove-cutover-update-trigger"),
    Checkpoint("V20261210_03__staff_approval_revocation.sql", "Staff approval FK and insert, delete and update triggers",
               ("auth_staff_approval",), "prove-staff-approval-triggers"),
    Checkpoint("V20261210_04__freeze_legacy_baselines.sql", "Four barrier, baseline and marker triggers",
               prospective="prove-barrier-baseline-and-marker-triggers"),
    Checkpoint("V20261210_05__account_email_change_intent.sql", "Email intent FK, address, version and state checks",
               ("auth_email_change_intent",)),
    Checkpoint("V20261210_06__terminal_student_accounts.sql", "Terminal account, chat archive, mail epoch and user trigger",
               ("auth_reenrollment_hold",), "prove-locked-definer-nine-triggers"),
    Checkpoint("V20261211_01__roommate_availability.sql", "Availability domain and deleted-account backfill and constraint",
               prospective="prove-roommate-availability-backfill"),
    Checkpoint("V20261213_01__privileged_audit_event.sql", "Audit event enums, checks, indexes and database timestamp",
               ("privileged_audit_event",), "prove-runtime-append-only-audit"),
    Checkpoint("V20261213_02__staff_mfa.sql", "Enrollment and credential FKs, durable tombstones and expanded audit enum",
               ("staff_mfa_enrollment", "staff_webauthn_credential"), "prove-runtime-staff-mfa-boundaries"),
    Checkpoint("V20261213_03__security_notice_outbox.sql", "Notice states, indexes, worker fields and privacy constraints",
               ("security_notice_outbox",), "prove-runtime-outbox-boundaries"),
    Checkpoint("V20261213_04__essential_notifications.sql", "Notification recipient and peer FKs, dedupe and paging indexes",
               ("user_notification",), "prove-runtime-notification-boundaries"),
)
VERSIONS = ("empty",) + tuple(p.script.split("__")[0][1:].replace("_", ".") for p in CHECKPOINTS)
RESOURCE = "BOOT-INF/classes/db/migration/"
HISTORY = "flyway_schema_history"
HISTORY_DDL = """CREATE TABLE `flyway_schema_history` (
  `installed_rank` int NOT NULL,
  `version` varchar(50) DEFAULT NULL,
  `description` varchar(200) NOT NULL,
  `type` varchar(20) NOT NULL,
  `script` varchar(1000) NOT NULL,
  `checksum` int DEFAULT NULL,
  `installed_by` varchar(100) NOT NULL,
  `installed_on` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `execution_time` int NOT NULL,
  `success` tinyint(1) NOT NULL,
  PRIMARY KEY (`installed_rank`),
  KEY `flyway_schema_history_s_idx` (`success`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci"""

TRIGGERS = (
    ("auth_identity_cutover_once", "auth_identity_cutover", "BEFORE", "UPDATE"),
    ("auth_staff_approval_insert", "auth_staff_approval", "AFTER", "INSERT"),
    ("auth_staff_approval_delete", "auth_staff_approval", "AFTER", "DELETE"),
    ("auth_staff_approval_immutable", "auth_staff_approval", "BEFORE", "UPDATE"),
    ("auth_legacy_grant_clearance", "auth_legacy_recovery_barrier", "BEFORE", "INSERT"),
    ("auth_legacy_baseline_capture", "auth_migration_baseline", "BEFORE", "INSERT"),
    ("auth_legacy_baseline_immutable", "auth_migration_baseline", "BEFORE", "UPDATE"),
    ("auth_identity_cutover_keep_marker", "auth_identity_cutover", "BEFORE", "DELETE"),
    ("auth_users_terminal_update", "users", "BEFORE", "UPDATE"),
)
TRIGGER_COUNTS = {13: 1, 14: 4, 15: 8, 16: 8}
DEF_UPDATE = "credential_version account_row_version reset_token reset_token_expires_at reset_token_digest reset_digest_expires_at"
DEF_SELECT = (
    (13, "auth_identity_cutover", "id enforcement_at"),
    (14, "auth_staff_approval", "account_id"),
    (15, "auth_legacy_recovery_barrier", "account_id cleared_at"),
    (15, "auth_migration_baseline", "account_id email baseline_version captured_at provenance_reference completed_at"),
    (17, "users", "id sign_in_email credential_version account_row_version reset_token reset_token_expires_at "
                  "reset_token_digest reset_digest_expires_at identity_hold email_verified_at auth_provider role status deleted_at"),
)


def ranks(current, target):
    require(current in VERSIONS and target in VERSIONS[1:], "INVALID_CHECKPOINT")
    before, after = VERSIONS.index(current), VERSIONS.index(target)
    require(after == before or after == before + 1, "INVALID_CHECKPOINT")
    return before, after


def tables(rank):
    return sorted([HISTORY, *(table for p in CHECKPOINTS[:rank] for table in p.tables)])


def artifact(path):
    with ZipFile(path) as jar:
        entries = [entry for entry in jar.infolist() if entry.filename.startswith(RESOURCE)
                   and entry.filename != RESOURCE]
        require(sorted(entry.filename for entry in entries) == sorted(RESOURCE + p.script for p in CHECKPOINTS)
                and all(entry.file_size <= 65536 for entry in entries), "ARTIFACT_OR_TRUST_MISMATCH")
        scripts = [jar.read(RESOURCE + p.script) for p in CHECKPOINTS]
    manifest = "".join(f"{sha(raw)}  src/main/resources/db/migration/{policy.script}\n"
                       for raw, policy in zip(scripts, CHECKPOINTS))
    require(sha(manifest.encode()) == MIGRATIONS, "ARTIFACT_OR_TRUST_MISMATCH")
    return scripts


def history_prefix(rows, rank, scripts):
    require(len(rows) == rank, "INVALID_HISTORY")
    for index, row in enumerate(rows):
        script = CHECKPOINTS[index].script
        description = script.split("__")[1][:-4].replace("_", " ")
        checksum = zlib.crc32(b"".join(scripts[index].removeprefix(b"\xef\xbb\xbf").splitlines()))
        if checksum >= 2**31:
            checksum -= 2**32
        require(type(row) is list and len(row) == 10
                and row[:6] == [index + 1, VERSIONS[index + 1], description, "SQL", script, checksum]
                and isinstance(row[6], str) and 0 < len(row[6]) <= 100
                and isinstance(row[7], str) and bool(re.fullmatch(r"\d{4}-\d\d-\d\d \d\d:\d\d:\d\d", row[7]))
                and type(row[8]) is int and row[8] >= 0 and row[9] == 1, "INVALID_HISTORY")


def trigger_bodies(scripts):
    bodies = {}
    for raw in scripts:
        source = raw.decode("utf-8")
        for name, timing, event, table, body in re.findall(
                r"CREATE TRIGGER (\w+) (BEFORE|AFTER) (\w+) ON (\w+)\s+FOR EACH ROW\s+(BEGIN[\s\S]*?END)//",
                source):
            require(name not in bodies, "INVALID_SCHEMA")
            bodies[name] = (table, timing, event, body)
    require(bodies.keys() == {row[0] for row in TRIGGERS}, "INVALID_SCHEMA")
    return bodies


def verify_triggers(rows, rank, scripts, principal, mode, collation):
    count = 9 if rank >= 17 else TRIGGER_COUNTS.get(rank, 0)
    bodies = trigger_bodies(scripts)
    require(len(rows) == count and {row[0] for row in rows} == {t[0] for t in TRIGGERS[:count]}, "INVALID_SCHEMA")
    for row in rows:
        name, table, timing, event, order, body, definer, actual_mode, charset, client_collation, db_collation = row
        require((table, timing, event, body.strip()) == bodies[name]
                and order == 1 and definer == principal and actual_mode == mode
                and charset == "utf8mb4" and client_collation == collation and db_collation == collation,
                "INVALID_SCHEMA")


def grants(schema, before, after=None):
    """Return exact direct grant atoms: (scope, privilege, optional column)."""
    result = set()

    def add(table, privileges, columns=""):
        if table == "*.*":
            scope = table
        elif table == "*":
            scope = f"`{schema.replace('_', chr(92) + '_')}`.*"
        else:
            scope = f"`{schema}`.`{table}`"
        result.update((scope, privilege, column) for privilege in privileges.split()
                      for column in (columns.split() or (None,)))

    for rank, table, columns in DEF_SELECT:
        if before >= rank:
            add(table, "TRIGGER")
            add(table, "SELECT", columns)
    if before >= 14:
        add("users", "UPDATE", DEF_UPDATE)
    if after is None:
        return result
    add(HISTORY, "SELECT")
    if before == after:
        return result
    add(HISTORY, "INSERT")
    add(HISTORY, "UPDATE", "installed_rank")
    if after <= 17:
        add("*", "CREATE ALTER INSERT INDEX REFERENCES SELECT")
    if after == 8:
        add("users", "UPDATE", "reset_token reset_token_expires_at")
    if after in (13, 14, 15):
        add("*.*", "SUPER")
        add("*", "TRIGGER")
        add("auth_identity_cutover", "TRIGGER")
        add("auth_migration_baseline", "TRIGGER")
        add("users", "UPDATE", DEF_UPDATE)
    if after == 17:
        add("*.*", "SUPER")
        add("users", "TRIGGER")
    if after == 18:
        add("users", "ALTER CREATE INSERT UPDATE")
    if after == 19:
        add("privileged_audit_event", "CREATE")
    if after == 20:
        add("staff_mfa_enrollment", "CREATE")
        add("staff_webauthn_credential", "CREATE")
        add("auth_staff_approval", "REFERENCES")
        add("users", "REFERENCES")
        add("privileged_audit_event", "ALTER CREATE INSERT")
    if after == 21:
        add("security_notice_outbox", "CREATE")
    if after == 22:
        add("user_notification", "CREATE")
        add("users", "REFERENCES")
    return result


def invariant_queries(rank):
    # Persistent invariants. Historical transitions additionally require prospective evidence.
    predicates = []
    if rank >= 7:
        predicates.append("NOT EXISTS (SELECT 1 FROM users WHERE (google_issuer IS NULL) <> (google_subject IS NULL))")
    if rank >= 12:
        predicates.extend(("(SELECT COUNT(*) FROM auth_identity_cutover WHERE id=1) = 1",
                           "(SELECT COUNT(*) FROM auth_identity_cutover) = 1",
                           "(SELECT COUNT(*) FROM auth_mail_admission WHERE id=1) = 1",
                           "(SELECT COUNT(*) FROM auth_mail_admission) = 1"))
    if rank >= 18:
        predicates.append("NOT EXISTS (SELECT 1 FROM users WHERE roommate_seeking NOT IN (0,1) "
                          "OR (CAST(status AS BINARY)='DELETED' AND roommate_seeking<>0))")
    return predicates


def preconditions(after):
    if after == 12:
        return ["NOT EXISTS (SELECT 1 FROM users GROUP BY "
                "LOWER(REGEXP_REPLACE(email, '^[[:space:][:cntrl:]]+|[[:space:][:cntrl:]]+$', '')) "
                "COLLATE utf8mb4_0900_bin HAVING COUNT(*) > 1)"]
    if after == 13:
        return ["NOT EXISTS (SELECT 1 FROM auth_migration_baseline)"]
    if after == 17:
        return ["NOT EXISTS (SELECT 1 FROM users WHERE BINARY status=BINARY 'DELETED' "
                "OR email IS NULL OR created_at IS NULL OR auth_provider IS NULL)"]
    return []


def transition_postconditions(after):
    if after == 8:
        return ["NOT EXISTS (SELECT 1 FROM users WHERE reset_token IS NOT NULL OR reset_token_expires_at IS NOT NULL)"]
    if after == 11:
        return [
            "NOT EXISTS (SELECT 1 FROM chat_members c JOIN messages m "
            "ON m.room_id=c.room_id AND m.sender_user_id<>c.user_id "
            "LEFT JOIN chat_message_reads r ON r.member_id=c.id AND r.message_id=m.id WHERE r.member_id IS NULL)",
            "NOT EXISTS (SELECT 1 FROM chat_message_reads r JOIN chat_members c ON c.id=r.member_id "
            "JOIN messages m ON m.id=r.message_id WHERE c.room_id<>m.room_id OR c.user_id=m.sender_user_id)",
        ]
    return []

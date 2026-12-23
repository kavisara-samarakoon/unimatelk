"""DB-local, single-use DBA authority for a verified empty installation."""
from collections import defaultdict
from contextlib import contextmanager
import fcntl
from hashlib import file_digest
import ipaddress
import os
from pathlib import Path
import re
import resource
import secrets
import stat
import subprocess
import sys
import time
from zipfile import ZipFile

from build import LIBRARIES, RUNTIME_SOURCES
from checkpoints import CHECKPOINTS, HISTORY, HISTORY_DDL, VERSIONS, artifact, grants, tables
from database import Database, account, grant_sql, principal, runtime_grants
from launch import (Deadline, ENV, MIGRATIONS, Refusal, boottime, decode, encode, fields, is_digest,
                    is_uuid, jdk_digest, protected, read, require, sha, utc)
from operations import publish_file

KIT = Path("/opt/unimatelk-first-install")
STATE = Path("/var/lib/unimatelk-first-install")
REVIEW = Path("/var/lib/unimatelk-first-install-review")
UNIT = Path("/etc/systemd/system/unimatelk-first-install.service")
SERVICE_CGROUP = Path("/sys/fs/cgroup/system.slice") / UNIT.name
CLAIM_LIMIT = 65536  # Allows JSON escaping of the exact plan, which read() caps at 8192 bytes.
PLAN = ("attemptId issuedAt admittedAt expiresAt admin observer runtime principal schema socket client "
        "clientSha256 serverSha256 ingress hostname endpoint port datadir serverUuid targetEpoch sqlMode "
        "artifactSha256 migrationsSha256 workerSha256 authoritySha256 unitSha256 trustSha256 leafSha256 "
        "referenceSha256 javaHome javaSha256 runnerUid runnerGid lockIdentity")
SUPER = ("*.*", "SUPER", None)
PHASES = ((0, 3), (3, 7), (7, 8), (8, 12), (12, 15), (15, 16), (16, 17), (17, 18), (18, 22), (22, 22))


def digest(path):
    protected(path)
    with path.open("rb") as stream:
        return file_digest(stream, "sha256").hexdigest()


def valid_invocation(invocation):
    return isinstance(invocation, str) and re.fullmatch("[0-9a-f]{32}", invocation) is not None


def claim_record(raw, invocation):
    require(valid_invocation(invocation), "INVALID_INVOCATION")
    return encode({"invocationId": invocation, "plan": raw.decode("utf-8")})


def read_claim(path):
    content = read(path, CLAIM_LIMIT)
    claim = decode(content)
    require(type(claim) is dict and set(claim) == {"invocationId", "plan"}
            and isinstance(claim["plan"], str) and valid_invocation(claim["invocationId"]),
            "INVALID_CLAIM")
    raw, invocation = claim["plan"].encode("utf-8"), claim["invocationId"]
    require(len(raw) <= 8192 and content == claim_record(raw, invocation), "INVALID_CLAIM")
    return raw, invocation


def require_unclaimed_slot(state):
    require(not any(os.path.lexists(state / name) for name in (
        "invocation.json", "result.json", "completion.json", "uncertain.json", "closed.json"))
        and not any(state.glob("phase-*")), "CLAIM_REQUIRED_FOR_EXISTING_STATE")


def stopped(runner_uid, cgroup=SERVICE_CGROUP, proc=Path("/proc")):
    status = subprocess.run(["/usr/bin/systemctl", "is-active", UNIT.name], env=ENV,
                            capture_output=True, text=True, timeout=5)
    require(status.returncode in {3, 4} and status.stdout.strip() in {"inactive", "unknown"}
            and not status.stderr, "SERVICE_STOP_UNPROVED")
    # An unloaded unit can have no cgroup. Validate the parent v2 hierarchy
    # before treating absence as empty.
    (cgroup.parent / "cgroup.controllers").read_text()
    try:
        events = (cgroup / "cgroup.events").read_text().splitlines()
    except FileNotFoundError:
        require(not os.path.lexists(cgroup), "SERVICE_STOP_UNPROVED")
    else:
        require([line for line in events if line.startswith("populated ")] == ["populated 0"],
                "SERVICE_STOP_UNPROVED")
    for entry in proc.iterdir():
        if entry.name.isdecimal():
            try:
                status_lines = (entry / "status").read_text(errors="replace").splitlines()
            except (FileNotFoundError, ProcessLookupError):
                continue
            ids = [line.split()[1:] for line in status_lines if line.startswith("Uid:")]
            require(len(ids) == 1 and len(ids[0]) == 4 and runner_uid not in ids[0], "WORKER_STOP_UNPROVED")


def needed(schema, before, after):
    rights = grants(schema, before)

    def add(table, privileges, *columns):
        rights.update((f"`{schema}`.`{table}`", privilege, column)
                      for privilege in privileges.split() for column in columns or (None,))

    def create(*names):
        for name in names:
            add(name, "CREATE")

    def alter(*names):
        for name in names:
            add(name, "CREATE ALTER INSERT")

    def references(*names):
        for name in names:
            add(name, "REFERENCES")

    add(HISTORY, "SELECT")
    if before != after:
        add(HISTORY, "INSERT")
        add(HISTORY, "UPDATE", "installed_rank")
    if after == 3:
        create(*CHECKPOINTS[0].tables)
        alter("users")
        references("users", "chat_rooms")
        # V2 checks the existing reports table. V3 creates its standalone index.
        add("users", "INDEX")
    elif after == 7:
        alter("reports", "profiles", "users")
        add("reports", "INDEX")
    elif after == 8:
        alter("users")
        add("users", "SELECT UPDATE", "reset_token", "reset_token_expires_at")
    elif after == 12:
        alter("match_requests", "profiles", "users")
        create("chat_message_reads", *CHECKPOINTS[11].tables)
        references("chat_members", "messages", "users", "auth_verification_address",
                   "auth_verification_family", "auth_migration_baseline")
        for name in ("chat_message_reads", "auth_identity_cutover", "auth_mail_admission"):
            add(name, "INSERT")
        add("chat_members", "SELECT", "id", "room_id", "user_id")
        add("messages", "SELECT", "id", "room_id", "sender_user_id")
    elif after == 15:
        rights.add(SUPER)
        create("auth_legacy_recovery_barrier", "auth_staff_approval")
        alter("auth_migration_baseline")
        references("users", "auth_legacy_recovery_barrier")
        for name in ("auth_identity_cutover", "auth_migration_baseline",
                     "auth_staff_approval", "auth_legacy_recovery_barrier"):
            add(name, "TRIGGER")
        rights.update(atom for atom in grants(schema, 15) if atom[1] == "UPDATE")
    elif after == 16:
        create("auth_email_change_intent")
        references("users")
    elif after == 17:
        rights.add(SUPER)
        alter("users", "chat_rooms", "auth_mail_admission")
        create("auth_reenrollment_hold")
        references("moderation_cases", "users")
        add("users", "TRIGGER")
    elif after == 18:
        alter("users")
        add("users", "UPDATE")
    elif before == 18:
        for rank in range(19, 23):
            rights.update(atom for atom in grants(schema, rank - 1, rank)
                          if atom[0] != f"`{schema}`.`{HISTORY}`")
    return rights


def grant(db, atoms, name):
    # MySQL authorizes grants on absent tables when CREATE is in the same statement.
    scopes = defaultdict(list)
    columns = defaultdict(list)
    for scope, privilege, column in sorted(atoms, key=lambda atom: (*atom[:2], atom[2] or "")):
        if column is None:
            scopes[scope].append(privilege)
        else:
            columns[scope, privilege].append(f"`{column}`")
    for (scope, privilege), names in columns.items():
        scopes[scope].append(f"{privilege} ({', '.join(names)})")
    if scopes:
        db.raw(";\n".join(f"GRANT {', '.join(rights)} ON {scope} TO {account(name)}"
                         for scope, rights in scopes.items()))


def cleanup_budget(seconds=45, clock=boottime):
    until = clock() + seconds

    def remaining():
        left = until - clock()
        require(left > 0, "DEADLINE_EXPIRED")
        return left
    return remaining


@contextmanager
def lock(path, identity):
    info = protected(path)
    require(f"{info.st_dev}:{info.st_ino}" == identity and stat.S_IMODE(info.st_mode) == 0o600,
            "LOCK_IDENTITY_CHANGED")
    with path.open("rb") as stream:
        try:
            fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise Refusal("CONCURRENT_ATTEMPT") from None
        require(os.path.samestat(os.fstat(stream.fileno()), protected(path)), "LOCK_IDENTITY_CHANGED")
        yield


def parse(raw):
    p = fields(raw, PLAN)
    for key in PLAN.split():
        if key.endswith("Sha256") or key == "targetEpoch":
            require(is_digest(p[key]))
    for key in ("principal", "runtime", "admin", "observer"):
        principal(p[key])
    require(len({p[key].split("@")[0].lower() for key in ("principal", "runtime", "admin", "observer")}) == 4
            and p["principal"] == "i02fixture@127.0.0.1" and p["ingress"] == "127.0.0.1"
            and p["admin"].endswith("@localhost") and p["observer"].endswith("@localhost")
            and str(ipaddress.IPv4Address(p["ingress"])) == p["ingress"]
            and str(ipaddress.IPv4Address(p["endpoint"])) == p["endpoint"]
            and re.fullmatch(r"[a-z0-9-]+(?:\.[a-z0-9-]+)+", p["hostname"])
            and re.fullmatch(r"[1-9][0-9]{0,4}", p["port"]) and int(p["port"]) <= 65535
            and re.fullmatch(r"[A-Z0-9_]+(?:,[A-Z0-9_]+)*", p["sqlMode"])
            and re.fullmatch(r"[A-Za-z0-9_]{1,64}", p["schema"])
            and p["schema"].lower() not in {"mysql", "sys", "information_schema", "performance_schema"}
            and is_uuid(p["attemptId"]) and is_uuid(p["serverUuid"]) and p["migrationsSha256"] == MIGRATIONS,
            "INVALID_TARGET")
    for key in ("datadir", "client", "socket", "javaHome"):
        path = p[key].removesuffix("/")
        require(re.fullmatch(r"/[a-zA-Z0-9_./+-]+", path) and str(Path(path)) == path
                and ".." not in Path(path).parts, "INVALID_TARGET")
    require(p["datadir"].endswith("/") and all(re.fullmatch("[1-9][0-9]{0,8}", p[key])
            for key in ("runnerUid", "runnerGid")), "INVALID_TARGET")
    return p


def signed_review(path, names, hash_field, expected, required):
    receipt = fields(read(path), f"{hash_field} observedAt validUntil {names}")
    require(receipt[hash_field] == expected and all(is_digest(receipt[key]) for key in names.split()),
            "INDEPENDENT_REVIEW_REQUIRED")
    observed, expires = utc(receipt["observedAt"]), utc(receipt["validUntil"])
    require(observed <= time.time() < expires and 0 < expires - observed <= 600 and expires >= required,
            "INDEPENDENT_REVIEW_EXPIRED")
    return receipt


class Install:
    def __init__(self, plan, db, observer, kit, state, elapsed, worker, record):
        self.plan, self.db, self.observer, self.kit, self.state = plan, db, observer, kit, state
        self.elapsed, self.worker, self.record = elapsed, worker, record
        self.custodians = [plan["admin"], plan["observer"]]

    def fence(self, login=False):
        self.observer.fence(self.custodians, migration_login=login)

    def empty(self):
        self.db.verify_server()
        self.fence()
        require(self.observer.empty_schema(), "TARGET_NOT_EMPTY")
        require(self.db.direct_grants(True) == self.db.direct_grants(True, self.plan["runtime"]) == set(),
                "INVALID_GRANTS")
        defaults = self.observer._metadata_inventory("""SELECT JSON_ARRAY(
            DEFAULT_CHARACTER_SET_NAME, DEFAULT_COLLATION_NAME)
            FROM information_schema.SCHEMATA WHERE SCHEMA_NAME=DATABASE()""")
        require(defaults == [["utf8mb4", "utf8mb4_0900_ai_ci"]], "INVALID_SCHEMA_DEFAULTS")

    def checkpoint(self, rank, scripts, reference):
        schema, history = self.observer.checkpoint(rank, scripts)
        require(schema == reference[str(rank)], "SCHEMA_REFERENCE_MISMATCH")
        # On a first install only the two historical control singletons may have rows.
        for name in tables(rank):
            if name != HISTORY:
                expected = 1 if name in ("auth_identity_cutover", "auth_mail_admission") else 0
                self.observer.data_checks([f"(SELECT COUNT(*) FROM `{name}`)={expected}"])
        return schema, history

    def authorization(self, remaining):
        self.db.remaining = self.observer.remaining = remaining

    def retire(self):
        self.db.verify_server()
        self.db.lock()
        prior = self.db.retired_state()
        self.db.retire_login()
        retired = self.db.retired_state()
        require(retired and retired != prior, "CREDENTIAL_RETIREMENT_UNPROVED")
        # The attempt started with zero sessions. The unique user, host and schema
        # must match this frozen target before Database.drain can terminate an ID.
        ids = [row[0] for row in self.db.sessions() if row[1] == principal(self.plan["principal"])[0]]
        self.db.drain(ids)
        present = self.db.direct_grants(locked=True)
        if SUPER in present:
            self.db.raw(next(grant_sql("REVOKE", {SUPER}, self.plan["principal"])), schema=False)
        require(SUPER not in self.db.direct_grants(locked=True)
                and self.observer.retired_state() == retired, "CREDENTIAL_RETIREMENT_UNPROVED")
        self.fence()
        return retired

    def issued_credential(self):
        user, host = principal(self.plan["principal"])
        rows = self.observer._metadata_rows(f"""SELECT JSON_ARRAY(account_locked, password_expired,
            COALESCE(JSON_CONTAINS_PATH(User_attributes,'one','$.additional_password'),0),
            CAST(SHA2(authentication_string,256) AS CHAR CHARACTER SET utf8mb4))
            FROM mysql.user WHERE User='{user}' AND Host='{host}'""")
        require(len(rows) == 1 and rows[0][:3] == ["Y", "N", 0] and is_digest(rows[0][3]),
                "CREDENTIAL_ISSUANCE_UNPROVED")
        return rows[0][3]

    def settle_grants(self, wanted, allowed):
        have = self.db.direct_grants(locked=True)
        require(have <= allowed | wanted, "INVALID_GRANTS")
        revoke = list(grant_sql("REVOKE", have - wanted, self.plan["principal"]))
        if revoke:
            self.db.raw(";\n".join(revoke))
        have = self.db.direct_grants(locked=True)
        require(have <= wanted, "INVALID_GRANTS")
        grant(self.db, wanted - have, self.plan["principal"])
        require(self.observer.direct_grants(locked=True) == wanted, "INVALID_GRANTS")

    def runtime(self, references):
        wanted = runtime_grants(references, self.plan["schema"], self.plan["runtime"])
        grant(self.db, wanted, self.plan["runtime"])
        require(self.observer.direct_grants(locked=True, name=self.plan["runtime"]) == wanted, "INVALID_RUNTIME_GRANTS")
        return wanted

    def apply(self, raw, scripts, reference, references, deadline, invocation):
        require(not os.path.lexists(self.state / "claim.json"), "ATTEMPT_CONSUMED")
        require_unclaimed_slot(self.state)
        claim = claim_record(raw, invocation)
        self.authorization(deadline.remaining)
        self.empty()
        self.record(self.state / "claim.json", claim)
        self.empty()
        self.db.raw(HISTORY_DDL)
        _, prior = self.checkpoint(0, scripts, reference)
        for index, (before, after) in enumerate(PHASES, 1):
            deadline.remaining()
            self.db.verify_server()
            self.fence()
            rights = needed(self.plan["schema"], before, after)
            retained = grants(self.plan["schema"], before)
            require(self.observer.direct_grants(locked=True) == retained, "INVALID_GRANTS")
            self.record(self.state / f"phase-{index:02}-started", encode([before, after]))
            # Start timing before any privilege staging or credential issuance.
            limit = cleanup_budget(75, self.elapsed)

            def remaining():
                return min(deadline.remaining(), limit())

            self.authorization(remaining)
            secret = secrets.token_urlsafe(45) + "Aa1_"
            name = account(self.plan["principal"])
            try:
                grant(self.db, rights - retained - {SUPER}, self.plan["principal"])
                self.db.raw(f"ALTER USER {name} IDENTIFIED BY '{secret}' ACCOUNT LOCK; ALTER USER {name} DISCARD OLD PASSWORD")
                issued = self.issued_credential()
                self.record(self.state / f"phase-{index:02}-issued", encode({"credential": issued}))
                self.fence()
                if SUPER in rights:
                    grant(self.db, {SUPER}, self.plan["principal"])
                require(self.observer.direct_grants(locked=True) == rights, "INVALID_GRANTS")
                self.db.activate()
                self.fence(login=True)
                self.worker(self, remaining, before, after, secret)
            finally:
                self.authorization(cleanup_budget(45, self.elapsed))
                retired = self.retire()
            self.authorization(deadline.remaining)
            require(issued != retired, "CREDENTIAL_RETIREMENT_UNPROVED")
            self.settle_grants(grants(self.plan["schema"], after), rights)
            schema, history = self.checkpoint(after, scripts, reference)
            require(history[:before] == prior and all(
                row[6] == principal(self.plan["principal"])[0] for row in history), "HISTORY_CHANGED")
            prior = history
            self.record(self.state / f"phase-{index:02}-completed",
                        encode({"schema": schema, "history": sha(encode(history)), "retired": retired}))
            print(f"PHASE {VERSIONS[before]} -> {VERSIONS[after]} migrations={after-before}", flush=True)
        self.runtime(references)
        self.fence()
        deadline.remaining()
        result = {"planSha256": sha(raw), "schema": schema, "history": sha(encode(history)),
                  "retired": retired}
        self.record(self.state / "result.json", encode(result))

    def completion(self, raw, invocation, result):
        require(not os.path.lexists(self.state / "uncertain.json"), "TERMINAL_STATE_UNCERTAIN")
        return encode({"state": "CLOSURE_PENDING", "planSha256": sha(raw),
                       "invocationId": invocation, "resultSha256": sha(result)})

    def finish(self, raw, invocation, terminal):
        require(read_claim(self.state / "claim.json") == (raw, invocation), "INVOCATION_CHANGED")
        completed = self.state / "completion.json"
        for path in (completed, self.state / "uncertain.json"):
            if os.path.lexists(path):
                evidence = decode(read(path))
                require(type(evidence) is dict and evidence.get("planSha256") == sha(raw)
                        and evidence.get("invocationId") == invocation, "TERMINAL_OWNERSHIP_CHANGED")
        try:
            require(terminal == ("success", "exited", "0"), "SERVICE_EXECUTION_UNCERTAIN")
            result = read(self.state / "result.json")
            completion = self.completion(raw, invocation, result)
            if os.path.lexists(completed):
                require(read(completed) == completion, "COMPLETION_CHANGED")
                return
            outcome = decode(result)
            self.db.verify_server()
            self.fence()
            retired = self.observer.retired_state()
            require(outcome["planSha256"] == sha(raw) and retired and outcome["retired"] == retired
                    and self.observer.direct_grants(locked=True) == grants(self.plan["schema"], 22),
                    "CREDENTIAL_RETIREMENT_UNPROVED")
            self.record(completed, completion)
        except Exception:
            self.contain_uncertain(raw, invocation)
            raise
        print("CLOSURE_PENDING", sha(result), flush=True)

    def contain_uncertain(self, raw, invocation):
        try:
            if not os.path.lexists(self.state / "uncertain.json"):
                self.record(self.state / "uncertain.json",
                            encode({"planSha256": sha(raw), "invocationId": invocation}))
        finally:
            self.authorization(cleanup_budget(45, self.elapsed))
            self.retire()
            print("CREDENTIAL_RETIRED_RECONCILIATION_REQUIRED", flush=True)

    def completed_result(self, raw):
        result = read(self.state / "result.json")
        claimed_plan, invocation = read_claim(self.state / "claim.json")
        require(raw == claimed_plan, "PLAN_CHANGED")
        require(read(self.state / "completion.json") == self.completion(raw, invocation, result),
                "COMPLETION_CHANGED")
        return result

    def reconcile(self, raw, scripts, reference, references):
        result_raw = self.completed_result(raw)
        self.db.verify_server()
        self.fence()
        schema, history = self.checkpoint(22, scripts, reference)
        retired = self.observer.retired_state()
        for index, (before, after) in enumerate(PHASES, 1):
            require(read(self.state / f"phase-{index:02}-started") == encode([before, after]), "PHASE_RECORD_CHANGED")
            issued = decode(read(self.state / f"phase-{index:02}-issued"))
            complete = decode(read(self.state / f"phase-{index:02}-completed"))
            require(set(issued) == {"credential"} and set(complete) == {"schema", "history", "retired"}
                    and is_digest(issued["credential"]) and all(is_digest(value) for value in complete.values())
                    and issued["credential"] != complete["retired"] and complete["schema"] == reference[str(after)],
                    "PHASE_RECORD_CHANGED")
        require(retired and retired == complete["retired"] and sha(encode(history)) == complete["history"] and result_raw == encode({"planSha256": sha(raw), "schema": schema,
                "history": sha(encode(history)), "retired": retired}), "RESULT_CHANGED")
        require(self.observer.direct_grants(locked=True) == grants(self.plan["schema"], 22)
                and self.observer.direct_grants(locked=True, name=self.plan["runtime"])
                == runtime_grants(references, self.plan["schema"], self.plan["runtime"]), "INVALID_GRANTS")
        return sha(result_raw)


def worker(install, remaining, before, after, secret, *, platform=None, identity=True):
    p, kit = install.plan, install.kit
    dist, system, arch, case = platform or ("MySQL Community Server - GPL", "Linux", "x86_64", "0")
    request = [p[key] for key in ("hostname", "endpoint", "port", "schema", "principal", "serverUuid", "datadir")]
    request.extend([dist, system, arch, p["sqlMode"], case, p["leafSha256"], str(kit / "trust.p12"),
                    VERSIONS[after], str(after - before), str(before)])
    java = Path(p["javaHome"]) / "bin/java"
    classpath = ":".join(str(path) for path in (kit / "worker.jar", *(kit / "lib" / lib for lib in LIBRARIES)))
    argv = [java, "-Xmx96m", "-Xss512k", "-XX:MaxMetaspaceSize=64m", "-XX:ReservedCodeCacheSize=24m",
            "-XX:MaxDirectMemorySize=16m", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1",
            "-XX:+DisableAttachMechanism", "-XX:-CreateCoredumpOnCrash", "-XX:ErrorFile=/dev/null",
            "-Djava.net.preferIPv4Stack=true", "-Duser.home=" + str(kit / "work"), "-Djava.io.tmpdir=" + str(kit / "work"),
            "-Djdk.net.hosts.file=" + str(kit / "hosts"), "-cp", classpath, "FirstInstall"]
    credentials = ({"user": int(p["runnerUid"]), "group": int(p["runnerGid"]), "extra_groups": []}
                   if identity else {})
    wire = ("\t".join(request) + "\n" + secret + "\n").encode()
    expected = [*(f"START {version}" for version in VERSIONS[before + 1:after + 1]), f"DONE {after-before}"]
    with subprocess.Popen(argv, cwd=kit / "work", env=ENV, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, **credentials) as child:
        try:
            while True:
                install.db.epoch()
                timeout = min(remaining(), 0.25)
                try:
                    output, _ = child.communicate(wire, timeout=timeout)
                    remaining()
                    install.db.epoch()
                    break
                except subprocess.TimeoutExpired:
                    wire = None
        finally:
            if child.poll() is None:
                child.kill()
                child.wait(timeout=5)
    lines = output.decode("utf-8", errors="replace").splitlines()
    if child.returncode:
        for line in lines:
            if re.fullmatch(r"FIRST_INSTALL SQL error=-?[0-9]+ state=(?:[A-Z0-9]{5}|unknown)", line):
                print(line, flush=True)
    require(child.returncode == 0 and lines == expected, "FLYWAY_PHASE_UNCERTAIN")


def inputs(p):
    require(jdk_digest(Path(p["javaHome"])) == p["javaSha256"], "JDK_CHANGED")
    for key, path in (("artifact", KIT / "release.jar"), ("worker", KIT / "worker.jar"),
                      ("authority", KIT / "first-install.pyz"), ("unit", UNIT), ("trust", KIT / "trust.p12")):
        require(digest(path) == p[key + "Sha256"], "RELEASE_INPUT_CHANGED")
    scripts = artifact(KIT / "release.jar")
    require(read(KIT / "hosts") == f'{p["endpoint"]} {p["hostname"]}\n'.encode(), "HOST_MAPPING_CHANGED")
    protected(KIT / "work", directory=True)
    require(not any((KIT / "work").iterdir()), "RELEASE_INPUT_CHANGED")
    with ZipFile(KIT / "release.jar") as release, ZipFile(KIT / "worker.jar") as runner:
        expected_entries = ["db/migration/" + item.script for item in CHECKPOINTS]
        require(sorted(name for name in runner.namelist() if name.startswith("db/")) ==
                sorted(["db/", "db/migration/", *expected_entries])
                and all(runner.read(name) == sql for name, sql in zip(expected_entries, scripts, strict=True)),
                "MIGRATION_INVENTORY_CHANGED")
        for name in LIBRARIES:
            require(release.namelist().count("BOOT-INF/lib/" + name) == 1
                    and digest(KIT / "lib" / name) == sha(release.read("BOOT-INF/lib/" + name)), "DEPENDENCY_CHANGED")
    reference = read(KIT / "reference.json")
    require(sha(reference) == p["referenceSha256"], "REFERENCE_CHANGED")
    fingerprints = decode(reference)
    require(set(fingerprints) == {"0", *(str(after) for _, after in PHASES)}
            and all(is_digest(value) for value in fingerprints.values()), "REFERENCE_CHANGED")
    with ZipFile(KIT / "first-install.pyz") as bundle:
        references = [bundle.read(path).decode() for path in RUNTIME_SOURCES]
    return scripts, fingerprints, references


def install_for(p, remaining):
    db_target = {**p, "version": "8.4.13"}
    db = Database(p, db_target, KIT / "work", remaining)
    observer = Database(p, db_target, KIT / "work", remaining, observer=True)
    return Install(p, db, observer, KIT, STATE, boottime, worker, publish_file)


def main():
    try:
        require(sys.platform == "linux" and os.uname().machine == "x86_64"
                and os.getuid() == os.geteuid() == 0 and sys.flags.isolated and sys.flags.no_site,
                "UNAPPROVED_HOST")
        require(len(sys.argv) == 2 and Path(sys.argv[0]) == KIT / "first-install.pyz", "UNAPPROVED_INVOCATION")
        os.umask(0o077)
        resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
        for directory in (KIT, STATE, REVIEW):
            protected(directory, directory=True)
        action = sys.argv[1]
        invocation = os.environ.get("INVOCATION_ID", "")
        if action in {"apply", "contain"}:
            require(Path("/proc/self/cgroup").read_text().splitlines()[-1].split(":")[-1]
                    == "/system.slice/unimatelk-first-install.service"
                    and valid_invocation(invocation), "REQUIRE_SYSTEMD_SERVICE")
        claim = STATE / "claim.json"
        if action == "contain" and not os.path.lexists(claim):
            require_unclaimed_slot(STATE)
            return
        claimed_action = action in {"contain", "close", "reconcile", "retire"}
        if claimed_action:
            raw, owner = read_claim(claim)
        else:
            raw = read(KIT / "plan.json")
        p = parse(raw)
        with lock(STATE / "release.lock", p["lockIdentity"]):
            if claimed_action:
                require(read_claim(claim) == (raw, owner), "CLAIM_CHANGED")
            if action == "contain":
                if os.path.lexists(STATE / "closed.json"):
                    return
                require(invocation == owner, "INVOCATION_CHANGED")
                terminal = tuple(os.environ.get(key) for key in ("SERVICE_RESULT", "EXIT_CODE", "EXIT_STATUS"))
                install_for(p, cleanup_budget()).finish(raw, invocation, terminal)
                return
            if action == "retire":
                require(not os.path.lexists(STATE / "closed.json"), "ATTEMPT_CLOSED")
                install_for(p, cleanup_budget()).contain_uncertain(raw, owner)
                return
            scripts, reference, references = inputs(p)
            if action == "inspect":
                install_for(p, cleanup_budget()).empty()
                print("EMPTY_AND_FENCED", sha(raw))
            elif action == "apply":
                require(not os.path.lexists(claim), "ATTEMPT_CONSUMED")
                require(raw == read(KIT / "plan.json"), "PLAN_CHANGED")
                require(Path("/proc/sys/kernel/yama/ptrace_scope").read_text().strip() in {"2", "3"}, "PTRACE_NOT_FENCED")
                deadline = Deadline(p)
                signed_review(REVIEW / "admit.json", "ownerDecision emptyVerification recovery linuxQualification",
                              "planSha256", sha(raw), deadline.expires)
                install_for(p, deadline.remaining).apply(raw, scripts, reference, references, deadline, invocation)
            elif action in {"reconcile", "close"}:
                require(not os.path.lexists(STATE / "closed.json"), "ATTEMPT_CLOSED")
                require(raw == read(KIT / "plan.json"), "PLAN_CHANGED")
                stopped(p["runnerUid"])
                install = install_for(p, cleanup_budget())
                result = install.reconcile(raw, scripts, reference, references)
                stopped(p["runnerUid"])
                if action == "close":
                    review = signed_review(REVIEW / "close.json", "reconciliation loginDenial restoredBackup",
                                           "resultSha256", result, time.time())

                    def fresh():
                        install.db.epoch()
                        require(utc(review["observedAt"]) <= time.time() < utc(review["validUntil"]),
                                "INDEPENDENT_REVIEW_EXPIRED")

                    publish_file(STATE / "closed.json", encode(review), before_rename=fresh)
                print("CLOSED" if action == "close" else "VERIFIED_CLOSURE_PENDING", result)
            else:
                raise Refusal("UNAPPROVED_INVOCATION")
    except (Refusal, OSError, ValueError, KeyError, IndexError, TypeError, subprocess.SubprocessError, RuntimeError) as error:
        print("FIRST_INSTALL", str(error) if isinstance(error, Refusal) else "INPUT_OR_EXECUTION_FAILURE", file=sys.stderr)
        raise SystemExit(1) from None

"""One-shot Linux release supervisor. See docs/operations/release-admission-contract.md."""

import ctypes
import datetime as dt
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import resource
import select
import signal
import socket
import stat
import struct
import subprocess
import sys
import time
import uuid

ROOT = Path("/var/lib/unimatelk-release")
AUDIT = Path("/var/lib/unimatelk-admission-audit")
BOOT = "org.springframework.boot.loader.launch.PropertiesLauncher"
MAIN = "com.unimatelk.migration.ReleaseMigrationRunner"
ENV = {"LANG": "C", "LC_ALL": "C", "TZ": "UTC"}
EVIDENCE = ("ownerAuthorization independentReview phasePolicy checkpointVerification "
            "targetReference targetEpoch admissionFence launcherQualification recoveryPoint previousClosure").split()
BINDINGS = ("attemptId generation approvalSha256 enrollmentSha256 artifactSha256 migrationsSha256 "
            "trustSha256 hostsSha256 launcherSha256 current target issuedAt admittedAt expiresAt").split()
PROFILE = "runnerUid runnerGid javaHome jdkTreeSha256 verifier verifierSha256"
MAX_LEDGER = 4 * 1024 * 1024
MAX_SECONDS = 600
PR_SET_PDEATHSIG = 1
PR_SET_NO_NEW_PRIVS = 38
MIGRATIONS = "bf9718ac5796f2450aab562ba46dc8d471de55b0bdf99dd003d976e08295e72c"


class Refusal(Exception):
    pass


def require(condition, reason="INVALID_ADMISSION"):
    if not condition:
        raise Refusal(reason)


def sha(raw):
    return hashlib.sha256(raw).hexdigest()


def is_digest(value):
    return isinstance(value, str) and re.fullmatch("[0-9a-f]{64}", value) is not None


def is_uuid(value):
    return (isinstance(value, str) and re.fullmatch(
        "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}", value) is not None
        and value != "00000000-0000-0000-0000-000000000000")


def is_sequence(value):
    return isinstance(value, str) and re.fullmatch("[1-9][0-9]{0,17}", value) is not None


def is_reference(value):
    return isinstance(value, str) and re.fullmatch("[A-Za-z0-9][A-Za-z0-9._:/-]{0,199}", value) is not None


def unique(pairs):
    result = dict(pairs)
    require(len(result) == len(pairs))
    return result


def decode(raw):
    return json.loads(raw.decode("utf-8"), object_pairs_hook=unique)


def encode(value):
    return (json.dumps(value, sort_keys=True, separators=(",", ":")) + "\n").encode("ascii")


def fields(raw, names):
    record = decode(raw)
    require(type(record) is dict and set(record) == {*names.split(), "formatVersion"}
            and type(record["formatVersion"]) is int and record["formatVersion"] == 1)
    require(all(isinstance(record[name], str) and len(record[name]) <= 256 for name in names.split()))
    return record


def protected(path, directory=False):
    require(path.is_absolute() and ".." not in path.parts)
    for entry in reversed(path.parents):
        metadata = entry.lstat()
        require(stat.S_ISDIR(metadata.st_mode) and metadata.st_uid == 0 and not metadata.st_mode & 0o022)
    metadata = path.lstat()
    require(metadata.st_uid == 0 and not metadata.st_mode & 0o022)
    if directory:
        require(stat.S_ISDIR(metadata.st_mode))
    else:
        require(stat.S_ISREG(metadata.st_mode) and metadata.st_nlink == 1)
    return metadata


def read(path, limit=8192):
    protected(path)
    with open_file(path) as stream:
        raw = stream.read(limit + 1)
    require(len(raw) <= limit)
    return raw


def open_file(path, flags=os.O_RDONLY):
    return os.fdopen(os.open(path, flags | os.O_NOFOLLOW), "rb" if flags == os.O_RDONLY else "ab")


def file_digest(path):
    protected(path)
    with open_file(path) as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def jdk_digest(home):
    protected(home, directory=True)
    lines = []
    for current, dirs, files in os.walk(home, onerror=_raise_walk_error):
        for name in dirs + files:
            path = Path(current) / name
            relative = path.relative_to(home).as_posix()
            require(re.fullmatch("[A-Za-z0-9._/+ -]+", relative), "UNAPPROVED_LAUNCHER")
            directory = name in dirs
            metadata = protected(path, directory=directory)
            digest = "directory" if directory else file_digest(path)
            lines.append(f"{relative}\t{stat.S_IMODE(metadata.st_mode):04o}\t{digest}\n")
    return sha("".join(sorted(lines)).encode("ascii"))


def _raise_walk_error(failure):
    raise failure


def utc(value):
    require(re.fullmatch("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z", value))
    return dt.datetime.fromisoformat(value).timestamp()


class Deadline:
    def __init__(self, record, wall=time.time, elapsed=time.monotonic):
        self.wall, self.elapsed = wall, elapsed
        self.issued, self.admitted, self.expires = map(utc, (
            record["issuedAt"], record["admittedAt"], record["expiresAt"]))
        self.start = elapsed()
        self.latest = wall()
        self.last_elapsed = 0
        require(self.issued <= self.admitted <= self.latest, "INVALID_ADMISSION")
        require(self.admitted < self.expires and self.expires - self.admitted <= MAX_SECONDS,
                "INVALID_ADMISSION")
        self.budget = self.expires - self.latest
        self.remaining()

    def remaining(self):
        now, elapsed = self.wall(), self.elapsed() - self.start
        require(now >= self.admitted and now >= self.latest - 0.25 and elapsed >= self.last_elapsed, "INVALID_TIME")
        self.latest = max(self.latest, now)
        self.last_elapsed = elapsed
        remaining = min(self.expires - now, self.budget - elapsed)
        require(remaining > 0, "DEADLINE_EXPIRED")
        return remaining


def reservation(raw):
    record = fields(raw, "state " + " ".join(BINDINGS + EVIDENCE))
    require(record["state"] == "RESERVED" and is_uuid(record["attemptId"]) and is_sequence(record["generation"])
            and all(is_reference(record[name]) for name in EVIDENCE)
            and all(is_digest(record[name]) for name in BINDINGS if name.endswith("Sha256"))
            and record["migrationsSha256"] == MIGRATIONS)
    version = r"[1-9][0-9]{0,7}(?:\.[0-9]{2})?"
    require(re.fullmatch(version, record["target"])
            and (record["current"] == "empty" or re.fullmatch(version, record["current"])))
    return record


def ledger_state(raw, ledger_id):
    lines = raw.splitlines(keepends=True)
    require(bool(lines) and lines[0] == encode({"formatVersion": 1, "ledgerId": ledger_id}),
            "CONSUMPTION_UNAVAILABLE")
    seen = set()
    active, generation, closure = None, 0, "genesis"
    previous = sha(lines[0])
    for line in lines[1:]:
        event = decode(line)
        require(type(event) is dict and line == encode(event) and event.get("previous") == previous,
                "CONSUMPTION_UNAVAILABLE")
        if event.get("event") == "CLAIMED":
            require(set(event) == {"event", "previous", "attemptId", "generation", "authoritySha256", "claimId"}
                    and is_uuid(event["attemptId"]) and event["attemptId"] not in seen and is_uuid(event["claimId"])
                    and is_sequence(event["generation"]) and int(event["generation"]) > generation
                    and is_digest(event["authoritySha256"]) and active is None, "CONSUMPTION_UNAVAILABLE")
            seen.add(event["attemptId"])
            active, generation = event, int(event["generation"])
        else:
            require(event.get("event") == "CLOSED" and active is not None
                    and set(event) == {"event", "previous", "attemptId", "claimId", "closureSha256"}
                    and event["attemptId"] == active["attemptId"] and event["claimId"] == active["claimId"]
                    and is_digest(event["closureSha256"]), "CONSUMPTION_UNAVAILABLE")
            active, closure = None, event["closureSha256"]
        previous = sha(line)
    return seen, active, generation, closure, previous


def claim(primary, mirror, ledger_id, record, authority_digest):
    # Caller holds the stable protected lock. Both ledgers pre-exist.
    try:
        raw = read(primary, MAX_LEDGER)
        require(raw == read(mirror, MAX_LEDGER), "CONSUMPTION_UNAVAILABLE")
        seen, active, generation, closure, previous = ledger_state(raw, ledger_id)
    except (OSError, ValueError, TypeError, UnicodeError):
        raise Refusal("CONSUMPTION_UNAVAILABLE") from None
    require(record["attemptId"] not in seen, "ATTEMPT_CONSUMED")
    require(active is None and record["previousClosure"] == closure, "CLOSURE_PENDING")
    require(int(record["generation"]) > generation, "AUTHORITY_MISMATCH")
    claim_id = str(uuid.uuid4())
    event = encode({"event": "CLAIMED", "previous": previous, "attemptId": record["attemptId"],
                    "generation": record["generation"], "authoritySha256": authority_digest, "claimId": claim_id})
    require(len(raw) + len(event) <= MAX_LEDGER, "CONSUMPTION_UNAVAILABLE")
    try:
        for path in (primary, mirror):
            with open_file(path, os.O_WRONLY | os.O_APPEND) as stream:
                stream.write(event)
                stream.flush()
                os.fsync(stream.fileno())
    except OSError:
        raise Refusal("DURABLE_EVIDENCE_FAILURE") from None
    claimed_bytes = raw + event
    require(read(primary, MAX_LEDGER) == claimed_bytes and read(mirror, MAX_LEDGER) == claimed_bytes,
            "CONSUMPTION_UNAVAILABLE")
    return claim_id, sha(claimed_bytes)


def approved_launch(record, attempt_dir, config):
    profile_raw = read(ROOT / "launcher.json")
    profile_digest = sha(profile_raw)
    require(profile_digest == record["launcherSha256"], "AUTHORITY_MISMATCH")
    require(read(AUDIT / "launcher-profile.sha256") == (profile_digest + "\n").encode("ascii"), "UNAPPROVED_LAUNCHER")
    profile = fields(profile_raw, PROFILE)
    uid, gid = (profile[name] for name in ("runnerUid", "runnerGid"))
    require(is_sequence(uid) and is_sequence(gid) and max(int(uid), int(gid)) < 2**31, "UNAPPROVED_LAUNCHER")
    home, verifier = Path(profile["javaHome"]), Path(profile["verifier"])
    java = home / "bin/java"
    require(jdk_digest(home) == profile["jdkTreeSha256"]
            and re.search(rb'^JAVA_VERSION="25(?:\.[0-9]+)*(?:[+-][^"\n]+)?"$', read(home / "release"), re.M),
            "UNAPPROVED_LAUNCHER")
    protected(java)
    work = ROOT / "work"
    protected(work, directory=True)
    require(not any(work.iterdir()), "UNAPPROVED_LAUNCHER")
    artifact, hosts, trust = (attempt_dir / name for name in ("release.jar", "hosts", "trust.p12"))
    require(file_digest(artifact) == record["artifactSha256"]
            and sha(read(hosts)) == record["hostsSha256"] and sha(read(trust, 65536)) == record["trustSha256"],
            "ARTIFACT_OR_TRUST_MISMATCH")
    for name, binding in (("approval.json", "approvalSha256"), ("target.json", "enrollmentSha256")):
        require(sha(read(attempt_dir / name)) == record[binding], "AUTHORITY_MISMATCH")
    # The verifier is an independently accepted I02 component. References alone confer no authority.
    expected = {"formatVersion": 1, "authoritySha256": sha(config), "verified": sorted(EVIDENCE)}
    try:
        require(file_digest(verifier) == profile["verifierSha256"], "EXTERNAL_EVIDENCE_UNVERIFIED")
        result = subprocess.run([verifier], cwd=work, env=ENV, input=config, stdout=subprocess.PIPE,
                                stderr=subprocess.DEVNULL, timeout=30, close_fds=True, start_new_session=True)
        require(result.returncode == 0 and result.stdout == encode(expected), "EXTERNAL_EVIDENCE_UNVERIFIED")
    except (OSError, subprocess.TimeoutExpired):
        raise Refusal("EXTERNAL_EVIDENCE_UNVERIFIED") from None
    argv = [java, "-XX:+DisableAttachMechanism", "-XX:-CreateCoredumpOnCrash", "-XX:+SuppressFatalErrorMessage",
            "-Djava.io.tmpdir=" + str(work), "-Duser.home=" + str(work),
            "-Djdk.net.hosts.file=" + str(hosts), "-Dloader.main=" + MAIN, "-cp", artifact, BOOT,
            "--attempt", record["attemptId"], "--current", record["current"], "--target", record["target"]]
    return argv, work, int(uid), int(gid)


def supervise(listener, child, uid, gid, deadline, verify, grant):
    connection = None
    try:
        while child.poll() is None and connection is None:
            if select.select([listener], [], [], min(0.25, deadline.remaining()))[0]:
                peer, _ = listener.accept()
                identity = peer.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, struct.calcsize("3i"))
                if struct.unpack("3i", identity) == (child.pid, uid, gid) and child.poll() is None:
                    connection = peer
                else:
                    peer.close()
        if connection is None:
            raise Refusal("PROTECTED_CONTEXT_MISSING")
        initialized = False
        while child.poll() is None:
            if not select.select([connection], [], [], min(0.25, deadline.remaining()))[0]:
                continue
            request = connection.recv(1)
            if not request:
                return child.wait(timeout=deadline.remaining())
            require(request == (b"C" if initialized else b"I"), "PROTECTED_CONTEXT_MISSING")
            try:
                verify()
                connection.settimeout(min(1, deadline.remaining()))
                connection.sendall(b"O" if initialized else b"O" + grant)
                initialized = True
            except Refusal as failure:
                connection.settimeout(0.25)
                connection.sendall(b"E" if str(failure) in {"DEADLINE_EXPIRED", "INVALID_TIME"} else b"A")
                raise
        return child.returncode
    finally:
        if connection is not None:
            connection.close()


def launch():
    require(sys.platform == "linux" and os.uname().machine == "x86_64" and os.getuid() == os.geteuid() == 0,
            "UNAPPROVED_LAUNCHER")
    require(sys.flags.isolated and sys.flags.no_site and len(sys.argv) == 1, "UNAPPROVED_LAUNCHER")
    require(Path("/proc/sys/kernel/yama/ptrace_scope").read_text().strip() in {"2", "3"}, "UNAPPROVED_LAUNCHER")
    os.umask(0o077)
    resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
    protected(ROOT, directory=True)
    protected(AUDIT, directory=True)
    lock_path = ROOT / "launch.lock"
    lock_stat = protected(lock_path)
    with open_file(lock_path, os.O_WRONLY) as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise Refusal("CLOSURE_PENDING") from None
        authority = ROOT / "operation.json"
        raw = read(authority)
        record = reservation(raw)
        attempt = ROOT / "attempts" / record["attemptId"]
        args, work, uid, gid = approved_launch(record, attempt, raw)
        ledger_id = read(ROOT / "ledger-id").decode("ascii").removesuffix("\n")
        require(is_uuid(ledger_id), "CONSUMPTION_UNAVAILABLE")
        password_path = attempt / "password"
        require(stat.S_IMODE(protected(password_path).st_mode) == 0o600, "INVALID_ADMISSION")
        password = read(password_path, 4096)
        require(0 < len(password) <= 4096)
        scope = ROOT / "supervisor.sock"
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as listener:
            # An orphaned socket is uncertainty. Only independent reconciliation removes it.
            listener.bind(str(scope))
            try:
                os.chmod(scope, 0o666)
                listener.listen(16)
                deadline = Deadline(record)
                digest = sha(raw)

                def verify():
                    try:
                        require(read(authority) == raw and os.path.samestat(protected(lock_path), lock_stat),
                                "AUTHORITY_MISMATCH")
                    except OSError:
                        raise Refusal("AUTHORITY_MISMATCH") from None
                    deadline.remaining()

                verify()
                primary, mirror = ROOT / "ledger", AUDIT / "ledger"
                claim_id, ledger_digest = claim(primary, mirror, ledger_id, record, digest)

                def verify_claim():
                    try:
                        require(sha(read(primary, MAX_LEDGER)) == ledger_digest
                                and sha(read(mirror, MAX_LEDGER)) == ledger_digest, "CONSUMPTION_UNAVAILABLE")
                    except OSError:
                        raise Refusal("CONSUMPTION_UNAVAILABLE") from None
                    verify()

                verify_claim()
                grant = digest.encode("ascii") + claim_id.encode("ascii") + struct.pack(">I", len(password)) + password
                supervisor_pid = os.getpid()
                prctl = ctypes.CDLL(None, use_errno=True).prctl

                def harden_child():
                    # Popen drops supplementary groups, GID and UID before this hook.
                    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0)
                            or prctl(PR_SET_PDEATHSIG, signal.SIGKILL, 0, 0, 0)
                            or os.getppid() != supervisor_pid):
                        os._exit(125)

                child = subprocess.Popen(args, cwd=work, env=ENV, stdin=subprocess.DEVNULL,
                                         user=uid, group=gid, extra_groups=[], umask=0o077, close_fds=True,
                                         preexec_fn=harden_child, start_new_session=True)
                try:
                    exit_status = supervise(listener, child, uid, gid, deadline, verify_claim, grant)
                    return 0 if exit_status == 0 else 1
                finally:
                    if child.poll() is None:
                        child.kill()
                    child.wait()
            finally:
                scope.unlink()


if __name__ == "__main__":
    try:
        status = launch()
    except Refusal as failure:
        print("SUPERVISOR " + str(failure), file=sys.stderr)
        status = 1
    except Exception:
        print("SUPERVISOR ADMISSION_UNAVAILABLE", file=sys.stderr)
        status = 1
    print("SUPERVISOR CLOSURE_PENDING_IF_CLAIMED", file=sys.stderr)
    sys.exit(status)

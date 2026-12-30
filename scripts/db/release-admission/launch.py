"""One-shot Linux release supervisor. See docs/operations/release-admission-contract.md."""

import ctypes
from contextlib import contextmanager
import datetime as dt
import fcntl
import hashlib
import json
import math
import os
from pathlib import Path
import re
import resource
import select
import selectors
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
MAX_VERIFIER_BYTES = 4096
MAX_VERIFIER_EXECUTABLE = 2 * 1024 * 1024
SUPERVISION_TICK = 0.25
PR_SET_PDEATHSIG = 1
PR_SET_NO_NEW_PRIVS = 38
HISTORICAL_22 = "bf9718ac5796f2450aab562ba46dc8d471de55b0bdf99dd003d976e08295e72c"
MIGRATIONS = "7eb71ae6b0c4c02d476e6819dac4c3c10d910856a5be8171c4b1bc53226fc0a4"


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


def boottime():
    require(sys.platform == "linux" and hasattr(time, "CLOCK_BOOTTIME"), "INVALID_TIME")
    return time.clock_gettime(time.CLOCK_BOOTTIME)


class Deadline:
    def __init__(self, record, wall=time.time, elapsed=boottime):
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
        require(math.isfinite(now) and math.isfinite(elapsed)
                and now >= self.admitted and now >= self.latest - 0.25 and elapsed >= self.last_elapsed,
                "INVALID_TIME")
        self.latest = max(self.latest, now)
        self.last_elapsed = elapsed
        remaining = min(self.expires - now, self.budget - elapsed)
        require(remaining > 0, "DEADLINE_EXPIRED")
        return remaining


def reservation(raw, *, historical_seal=False):
    record = fields(raw, "state " + " ".join(BINDINGS + EVIDENCE))
    require(record["state"] == "RESERVED" and is_uuid(record["attemptId"]) and is_sequence(record["generation"])
            and all(is_reference(record[name]) for name in EVIDENCE)
            and all(is_digest(record[name]) for name in BINDINGS if name.endswith("Sha256"))
            and (record["migrationsSha256"] == MIGRATIONS
                 or (historical_seal and record["migrationsSha256"] == HISTORICAL_22
                     and record["target"] == "20261213.04")))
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
        if event.get("event") in {"RESERVED", "CLAIMED"}:
            require(set(event) == {"event", "previous", "attemptId", "generation", "authoritySha256", "claimId"}
                    and is_uuid(event["attemptId"]) and is_uuid(event["claimId"])
                    and is_sequence(event["generation"]) and is_digest(event["authoritySha256"]),
                    "CONSUMPTION_UNAVAILABLE")
            if active is None:
                # Historical I01 ledgers may contain a direct CLAIMED event.
                require(event["attemptId"] not in seen and int(event["generation"]) > generation,
                        "CONSUMPTION_UNAVAILABLE")
            else:
                require(active["event"] == "RESERVED" and event["event"] == "CLAIMED"
                        and all(active[k] == event[k] for k in ("attemptId", "generation", "authoritySha256", "claimId")),
                        "CONSUMPTION_UNAVAILABLE")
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


def read_ledgers(primary, mirror, ledger_id):
    try:
        raw = read(primary, MAX_LEDGER)
        require(raw == read(mirror, MAX_LEDGER), "CONSUMPTION_UNAVAILABLE")
        return raw, ledger_state(raw, ledger_id)
    except (OSError, ValueError, TypeError, UnicodeError):
        raise Refusal("CONSUMPTION_UNAVAILABLE") from None


def closed_event(active, previous, intent_digest):
    return {"event": "CLOSED", "previous": previous, "attemptId": active["attemptId"],
            "claimId": active["claimId"], "closureSha256": intent_digest}


def require_closure_capacity(raw, claim, *, reservation=None):
    # The intent digest is unknown until reconciliation, but its encoded length is fixed.
    tail = closed_event(claim, sha(encode(claim)), "0" * 64)
    reserved_bytes = len(encode(reservation)) if reservation is not None else 0
    require(len(raw) + reserved_bytes + len(encode(claim)) + len(encode(tail)) <= MAX_LEDGER,
            "CONSUMPTION_UNAVAILABLE")


def append_event(primary, mirror, raw, event):
    # Caller holds the stable protected lock. Both ledgers pre-exist.
    event = encode(event)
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
    return sha(claimed_bytes)


def synchronize_closure(primary, mirror, base, event, check):
    """Recover only the exact prepared tail. A readable tail is never a sync result."""
    tail = encode(event)
    expected = base + tail
    require(len(expected) <= MAX_LEDGER, "CONSUMPTION_UNAVAILABLE")
    offsets = []
    for path in (primary, mirror):
        raw = read(path, MAX_LEDGER)
        require(raw.startswith(base) and expected.startswith(raw), "CONSUMPTION_UNAVAILABLE")
        offsets.append(len(raw) - len(base))
    try:
        for path, offset in zip((primary, mirror), offsets):
            check()
            with open_file(path, os.O_WRONLY | os.O_APPEND) as stream:
                missing = tail[offset:]
                if missing:
                    require(stream.write(missing) == len(missing), "DURABLE_EVIDENCE_FAILURE")
                stream.flush()
                os.fsync(stream.fileno())
            check()
    except OSError:
        raise Refusal("DURABLE_EVIDENCE_FAILURE") from None
    require(all(read(path, MAX_LEDGER) == expected for path in (primary, mirror)), "CONSUMPTION_UNAVAILABLE")
    check()


def claim(primary, mirror, ledger_id, record, authority_digest, *, require_reservation=False):
    raw, (seen, active, generation, closure, previous) = read_ledgers(primary, mirror, ledger_id)
    attempt = record["attemptId"]
    if active is not None and active["event"] == "RESERVED" and attempt == active["attemptId"]:
        require(record["generation"] == active["generation"] and authority_digest == active["authoritySha256"],
                "AUTHORITY_MISMATCH")
        claim_id = active["claimId"]
    else:
        require(attempt not in seen, "ATTEMPT_CONSUMED")
        require(active is None and not require_reservation, "CLOSURE_PENDING")
        require(int(record["generation"]) > generation, "AUTHORITY_MISMATCH")
        claim_id = str(uuid.uuid4())
    require(record["previousClosure"] == closure, "CLOSURE_PENDING")
    event = {"event": "CLAIMED", "previous": previous, "attemptId": attempt,
             "generation": record["generation"], "authoritySha256": authority_digest, "claimId": claim_id}
    require_closure_capacity(raw, event)
    return claim_id, append_event(primary, mirror, raw, event)


def bounded_command(argv, cwd, input_bytes, output_limit, remaining, *, isolate=False, parent_bound=False):
    """Pump both pipes under one deadline. The pinned verifier owns no detached children."""
    def limits():
        for name, value in ((resource.RLIMIT_AS, 256 * 1024**2), (resource.RLIMIT_CPU, 20),
                            (resource.RLIMIT_NOFILE, 32), (resource.RLIMIT_FSIZE, 0)):
            resource.setrlimit(name, (value, value))

    parent = os.getpid()

    def bind_parent():
        prctl = ctypes.CDLL(None, use_errno=True).prctl
        if prctl(PR_SET_PDEATHSIG, signal.SIGKILL, 0, 0, 0) or os.getppid() != parent:
            os._exit(125)

    remaining()
    require(len(input_bytes) <= 65536, "EXTERNAL_EVIDENCE_UNVERIFIED")
    with subprocess.Popen(argv, cwd=cwd, env=ENV, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                          stderr=subprocess.DEVNULL, close_fds=True, start_new_session=isolate,
                          preexec_fn=limits if isolate else bind_parent if parent_bound else None) as child:
        try:
            output = bytearray()
            pending = memoryview(input_bytes)
            with selectors.DefaultSelector() as selector:
                for stream in (child.stdin, child.stdout):
                    os.set_blocking(stream.fileno(), False)
                selector.register(child.stdout, selectors.EVENT_READ)
                if pending:
                    selector.register(child.stdin, selectors.EVENT_WRITE)
                else:
                    child.stdin.close()
                while selector.get_map():
                    for key, _ in selector.select(min(SUPERVISION_TICK, remaining())):
                        if key.fileobj == child.stdin:
                            pending = pending[os.write(key.fd, pending):]
                            if not pending:
                                selector.unregister(key.fileobj)
                                child.stdin.close()
                        else:
                            chunk = os.read(key.fd, min(4096, output_limit + 1 - len(output)))
                            if not chunk:
                                selector.unregister(key.fileobj)
                            output.extend(chunk)
                            require(len(output) <= output_limit, "EXTERNAL_EVIDENCE_UNVERIFIED")
            # waitid preserves the PID while we clean up its process group.
            if isolate:
                while os.waitid(os.P_PID, child.pid, os.WEXITED | os.WNOHANG | os.WNOWAIT) is None:
                    time.sleep(min(0.025, remaining()))
            status = child.wait(timeout=remaining()) if not isolate else None
        finally:
            if isolate:
                try:
                    os.killpg(child.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
            elif child.poll() is None:
                child.kill()
            if isolate:
                status = child.wait()
    require(status == 0, "EXTERNAL_EVIDENCE_UNVERIFIED")
    return bytes(output)


def verify_external(verifier, work, config, deadline=None):
    clock = boottime if deadline is not None else time.monotonic
    end = clock() + 30

    def remaining():
        left = end - clock()
        require(left > 0, "EXTERNAL_EVIDENCE_UNVERIFIED")
        return min(left, deadline.remaining()) if deadline is not None else left

    expected = {"formatVersion": 1, "authoritySha256": sha(config), "verified": sorted(EVIDENCE)}
    try:
        output = bounded_command([verifier], work, config, MAX_VERIFIER_BYTES, remaining, isolate=True)
    except (OSError, subprocess.SubprocessError):
        raise Refusal("EXTERNAL_EVIDENCE_UNVERIFIED") from None
    require(output == encode(expected), "EXTERNAL_EVIDENCE_UNVERIFIED")


def approved_launch(record, attempt_dir, config, deadline=None):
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
    require(protected(verifier).st_size <= MAX_VERIFIER_EXECUTABLE
            and file_digest(verifier) == profile["verifierSha256"], "EXTERNAL_EVIDENCE_UNVERIFIED")
    verify_external(verifier, work, config, deadline)
    argv = [java, "-XX:+DisableAttachMechanism", "-XX:-CreateCoredumpOnCrash", "-XX:+SuppressFatalErrorMessage",
            "-Djava.io.tmpdir=" + str(work), "-Duser.home=" + str(work),
            "-Djdk.net.hosts.file=" + str(hosts), "-Dloader.main=" + MAIN, "-cp", artifact, BOOT,
            "--attempt", record["attemptId"], "--current", record["current"], "--target", record["target"]]
    return argv, work, int(uid), int(gid)


def supervise(listener, child, uid, gid, deadline, verify, grant, check_authority=None):
    check_authority = check_authority or verify
    connection = None
    try:
        while child.poll() is None and connection is None:
            check_authority()
            if select.select([listener], [], [], min(SUPERVISION_TICK, deadline.remaining()))[0]:
                peer, _ = listener.accept()
                try:
                    if peer_credentials(peer) == (child.pid, uid, gid) and child.poll() is None:
                        connection = peer
                finally:
                    if connection is None:
                        peer.close()
        if connection is None:
            raise Refusal("PROTECTED_CONTEXT_MISSING")
        initialized = False
        while child.poll() is None:
            if not select.select([connection], [], [], min(SUPERVISION_TICK, deadline.remaining()))[0]:
                check_authority()
                continue
            request = connection.recv(1)
            if not request:
                require(initialized, "PROTECTED_CONTEXT_MISSING")
                while child.poll() is None:
                    check_authority()
                    time.sleep(min(0.025, deadline.remaining()))
                return child.returncode
            require(request == (b"C" if initialized else b"I"), "PROTECTED_CONTEXT_MISSING")
            try:
                verify()
                connection.settimeout(min(1, deadline.remaining()))
                connection.sendall(b"O" if initialized else b"O" + grant)
                initialized = True
            except Refusal as failure:
                try:
                    connection.settimeout(SUPERVISION_TICK)
                    connection.sendall(b"E" if str(failure) in {"DEADLINE_EXPIRED", "INVALID_TIME"} else b"A")
                except OSError:
                    pass
                raise
        return child.returncode
    finally:
        if connection is not None:
            connection.close()


def require_host():
    require(sys.platform == "linux" and os.uname().machine == "x86_64" and os.getuid() == os.geteuid() == 0,
            "UNAPPROVED_LAUNCHER")
    require(sys.flags.isolated and sys.flags.no_site, "UNAPPROVED_LAUNCHER")
    os.umask(0o077)
    resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
    protected(ROOT, directory=True)
    protected(AUDIT, directory=True)


@contextmanager
def launch_lock():
    lock_path = ROOT / "launch.lock"
    lock_stat = protected(lock_path)
    with open_file(lock_path, os.O_WRONLY) as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise Refusal("CLOSURE_PENDING") from None
        require(os.path.samestat(os.fstat(lock.fileno()), lock_stat), "AUTHORITY_MISMATCH")
        yield lock_path, lock_stat


def ledger_paths():
    ledger_id = read(ROOT / "ledger-id").decode("ascii").removesuffix("\n")
    require(is_uuid(ledger_id), "CONSUMPTION_UNAVAILABLE")
    return ROOT / "ledger", AUDIT / "ledger", ledger_id


def assert_not_invalidated(attempt):
    require(not os.path.lexists(AUDIT / "invalidated" / attempt), "AUTHORITY_MISMATCH")


def credential_lease_path(attempt):
    require(is_uuid(attempt), "INVALID_ADMISSION")
    return AUDIT / "containment" / (attempt + ".lease")


def credential_lease_live(attempt):
    path = credential_lease_path(attempt)
    if not os.path.lexists(path):
        return False
    metadata = protected(path)
    with open_file(path, os.O_WRONLY) as lock:
        require(os.path.samestat(os.fstat(lock.fileno()), metadata), "AUTHORITY_MISMATCH")
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return True
    return False


def assert_credential_lease(attempt, authority_digest):
    require(credential_lease_live(attempt), "CREDENTIAL_LEASE_UNAVAILABLE")
    lease = decode(read(credential_lease_path(attempt)))
    require(type(lease) is dict and set(lease) == {
        "authoritySha256", "wallExpiryNs", "elapsedExpiryNs", "publisherPid", "publisherStart"
    }
            and lease["authoritySha256"] == authority_digest
            and type(lease["wallExpiryNs"]) is int and type(lease["elapsedExpiryNs"]) is int
            and type(lease["publisherPid"]) is int and lease["publisherPid"] > 1
            and publisher_start(lease["publisherPid"]) == lease["publisherStart"]
            and time.time_ns() < lease["wallExpiryNs"] and boottime() * 1e9 < lease["elapsedExpiryNs"],
            "CREDENTIAL_LEASE_UNAVAILABLE")


def publisher_start(pid):
    # Field 3 is state and field 22 is starttime, after the parenthesized comm field.
    try:
        process = (Path("/proc") / str(pid) / "stat").read_text().rsplit(")", 1)[1].split()
        require(process[0] not in {"Z", "X", "x"}, "CREDENTIAL_LEASE_UNAVAILABLE")
        return process[19]
    except (OSError, IndexError):
        raise Refusal("CREDENTIAL_LEASE_UNAVAILABLE") from None


def path_identity(path, kind):
    info = path.lstat()
    require(Path(os.path.realpath(path)) == path and kind(info.st_mode), "INVALID_TARGET")
    return [info.st_dev, info.st_ino]


def peer_credentials(sock):
    options = sock.getsockopt(socket.SOL_SOCKET, socket.SO_PEERCRED, struct.calcsize("3i"))
    return struct.unpack("3i", options)


def mysql_process(socket_path, datadir, pid):
    proc = Path("/proc") / str(pid)
    process_stat = (proc / "stat").read_text()
    # The comm field can contain spaces and parentheses. Field 22 is starttime.
    start = process_stat.rsplit(")", 1)[1].split()[19]
    executable = (proc / "exe").stat()
    return sha(encode([
        Path("/etc/machine-id").read_text().strip(), Path("/proc/sys/kernel/random/boot_id").read_text().strip(),
        pid, start, executable.st_dev, executable.st_ino, path_identity(socket_path, stat.S_ISSOCK),
        path_identity(datadir, stat.S_ISDIR),
    ]))


def connect_epoch(socket_path, datadir):
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as connection:
        connection.settimeout(1)
        connection.connect(str(socket_path))
        pid, uid, _ = peer_credentials(connection)
    require(pid > 1 and uid != 0, "INVALID_TARGET")
    return pid, mysql_process(socket_path, datadir, pid)


def launch():
    require_host()
    require(len(sys.argv) == 1 and Path("/proc/sys/kernel/yama/ptrace_scope").read_text().strip() in {"2", "3"},
            "UNAPPROVED_LAUNCHER")
    with launch_lock() as (lock_path, lock_stat):
        authority = ROOT / "operation.json"
        raw = read(authority)
        record = reservation(raw)
        assert_not_invalidated(record["attemptId"])
        assert_credential_lease(record["attemptId"], sha(raw))
        deadline = Deadline(record)
        attempt = ROOT / "attempts" / record["attemptId"]
        args, work, uid, gid = approved_launch(record, attempt, raw, deadline)
        target = decode(read(attempt / "target.json"))
        database = decode(read(attempt / "database.json"))
        db_socket, datadir = Path(database["socket"]), Path(target["datadir"])
        db_pid, epoch = connect_epoch(db_socket, datadir)
        require(epoch == record["targetEpoch"], "AUTHORITY_MISMATCH")
        root_stat = protected(ROOT, directory=True)
        require(root_stat.st_gid == gid and stat.S_IMODE(root_stat.st_mode) == 0o750, "UNAPPROVED_LAUNCHER")
        primary, mirror, ledger_id = ledger_paths()
        password_path = attempt / "password"
        require(stat.S_IMODE(protected(password_path).st_mode) == 0o600, "INVALID_ADMISSION")
        password = read(password_path, 4096)
        require(0 < len(password) <= 4096)
        scope = ROOT / "supervisor.sock"
        with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as listener:
            # An orphaned socket is uncertainty. Only independent reconciliation removes it.
            listener.bind(str(scope))
            try:
                os.chown(scope, 0, gid, follow_symlinks=False)
                os.chmod(scope, 0o660)
                listener.listen(4)
                digest = sha(raw)

                def verify():
                    try:
                        require(read(authority) == raw and os.path.samestat(protected(lock_path), lock_stat),
                                "AUTHORITY_MISMATCH")
                        assert_not_invalidated(record["attemptId"])
                        assert_credential_lease(record["attemptId"], digest)
                        require(mysql_process(db_socket, datadir, db_pid) == epoch, "AUTHORITY_MISMATCH")
                    except OSError:
                        raise Refusal("AUTHORITY_MISMATCH") from None
                    deadline.remaining()

                verify()
                claim_id, ledger_digest = claim(primary, mirror, ledger_id, record, digest, require_reservation=True)

                def ledger_identity(path):
                    metadata = protected(path)
                    return metadata.st_dev, metadata.st_ino, metadata.st_size, metadata.st_ctime_ns

                claimed_identities = (ledger_identity(primary), ledger_identity(mirror))

                def verify_running():
                    verify()
                    require((ledger_identity(primary), ledger_identity(mirror)) == claimed_identities,
                            "CONSUMPTION_UNAVAILABLE")

                def verify_claim():
                    try:
                        require(sha(read(primary, MAX_LEDGER)) == ledger_digest
                                and sha(read(mirror, MAX_LEDGER)) == ledger_digest, "CONSUMPTION_UNAVAILABLE")
                    except OSError:
                        raise Refusal("CONSUMPTION_UNAVAILABLE") from None
                    verify_running()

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
                    exit_status = supervise(listener, child, uid, gid, deadline, verify_claim, grant, verify_running)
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

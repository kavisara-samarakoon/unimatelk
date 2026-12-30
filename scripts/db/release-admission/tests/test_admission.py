"""Portable tests. Linux-only trust boundaries are modeled explicitly in these tests."""

from datetime import datetime, timedelta, timezone
import fcntl
import multiprocessing
import os
from pathlib import Path
import resource
import sys
import tempfile
import time
import unittest
from unittest.mock import Mock, patch
import uuid

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import checkpoints as policy
import database as mysql
import launch
import operations as dba


class TimeAndVerifier(unittest.TestCase):
    def test_resume_cannot_extend_the_budget_even_with_stalled_wall_time(self):
        wall = 1797940801.0
        stamp = lambda moment: datetime.fromtimestamp(moment, timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        record = {"issuedAt": stamp(wall - 1), "admittedAt": stamp(wall), "expiresAt": stamp(wall + 2)}
        with patch.object(launch.sys, "platform", "linux"), patch.object(launch.time, "CLOCK_BOOTTIME", 7, create=True):
            with patch.object(launch.time, "clock_gettime", side_effect=[100, 100, 103]) as clock:
                deadline = launch.Deadline(record, lambda: wall)
                with self.assertRaisesRegex(launch.Refusal, "DEADLINE_EXPIRED"):
                    deadline.remaining()
                self.assertEqual([call.args for call in clock.call_args_list], [(7,), (7,), (7,)])

    def test_unsupported_clock_refuses_production_deadline(self):
        with patch.object(launch.sys, "platform", "darwin"):
            with self.assertRaisesRegex(launch.Refusal, "INVALID_TIME"):
                launch.boottime()

    def test_verifier_response_is_bounded_and_exact(self):
        raw = b"reservation\n"
        response = launch.encode({"formatVersion": 1, "authoritySha256": launch.sha(raw),
                                  "verified": sorted(launch.EVIDENCE)})
        for candidate in (b"{bad JSON", response + b"\n", response.replace(b"formatVersion", b"other"),
                          response.replace(launch.sha(raw).encode(), b"0" * 64)):
            with self.subTest(candidate=candidate[:32]), patch.object(launch, "bounded_command", return_value=candidate):
                with self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                    launch.verify_external(Path("/test"), Path("/tmp"), raw)
        with patch.object(launch, "bounded_command", return_value=response) as invoke:
            launch.verify_external(Path("/test"), Path("/tmp"), raw)
            self.assertEqual(invoke.call_args.args[2:4], (raw, launch.MAX_VERIFIER_BYTES))
            self.assertTrue(invoke.call_args.kwargs["isolate"])

    def command(self, code, timeout=2):
        end = time.monotonic() + timeout

        def remaining():
            left = end - time.monotonic()
            launch.require(left > 0, "TEST_DEADLINE")
            return left

        setrlimit = resource.setrlimit
        killpg = os.killpg

        def portable_limits(name, limits):
            # Darwin does not support this Linux address-space ceiling.
            if sys.platform != "darwin" or name != resource.RLIMIT_AS:
                setrlimit(name, limits)

        def portable_killpg(group, sig):
            try:
                killpg(group, sig)
            except PermissionError:
                # Darwin may report EPERM for a group containing only its unreaped leader.
                if sys.platform != "darwin" or os.waitid(os.P_PID, group, os.WEXITED | os.WNOHANG | os.WNOWAIT) is None:
                    raise

        with patch.object(launch.resource, "setrlimit", portable_limits), patch.object(launch.os, "killpg", portable_killpg):
            return launch.bounded_command([sys.executable, "-I", "-c", code], SCRIPTS, b"hello", 256,
                                          remaining, isolate=True)

    def test_actual_bounded_process_has_fixed_environment(self):
        self.assertEqual(self.command("import os,sys; print(sys.stdin.read(), os.environ.get('HOME'))"),
                         b"hello None\n")

    def test_actual_oversize_and_delayed_output(self):
        with self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
            self.command("import sys; sys.stdin.read(); sys.stdout.write('x'*400000)")
        with self.assertRaisesRegex(launch.Refusal, "TEST_DEADLINE"):
            self.command("import time; time.sleep(10)", timeout=0.2)

    def test_actual_output_file_and_descriptors_are_limited(self):
        self.assertEqual(self.command("import resource; print(resource.getrlimit(resource.RLIMIT_NOFILE));"
                                      "print(resource.getrlimit(resource.RLIMIT_FSIZE))"), b"(32, 32)\n(0, 0)\n")

    def test_actual_descendant_keeps_pipe_open_until_process_group_is_killed(self):
        with self.assertRaisesRegex(launch.Refusal, "TEST_DEADLINE"):
            self.command("import os,time; result=os.fork(); time.sleep(10) if result==0 else None", timeout=0.3)

    def test_alternate_peer_is_closed_without_receiving_a_grant(self):
        child, peer, listener, deadline = Mock(pid=431), Mock(), Mock(), Mock()
        child.poll.side_effect = [None, 0]
        listener.accept.return_value = (peer, None)
        deadline.remaining.return_value = 1
        with patch.object(launch.select, "select", return_value=([listener], [], [])), patch.object(
                launch, "peer_credentials", return_value=(123, 1500, 1500)):
            with self.assertRaisesRegex(launch.Refusal, "PROTECTED_CONTEXT_MISSING"):
                launch.supervise(listener, child, 1500, 1500, deadline, Mock(), b"secret")
        peer.close.assert_called_once()
        peer.sendall.assert_not_called()

    def test_idle_supervision_detects_revocation_and_stops_permits(self):
        child, peer, listener, deadline = Mock(pid=431), Mock(), Mock(), Mock()
        child.poll.return_value = None
        listener.accept.return_value = (peer, None)
        peer.recv.return_value = b"I"
        deadline.remaining.return_value = 1
        idle = Mock(side_effect=[None, launch.Refusal("AUTHORITY_MISMATCH")])
        verify = Mock()
        with patch.object(launch, "peer_credentials", return_value=(431, 1500, 1500)), patch.object(
                launch.select, "select", side_effect=[([listener], [], []), ([peer], [], []), ([], [], [])]):
            with self.assertRaisesRegex(launch.Refusal, "AUTHORITY_MISMATCH"):
                launch.supervise(listener, child, 1500, 1500, deadline, verify, b"secret", idle)
        verify.assert_called_once()
        peer.sendall.assert_called_once_with(b"Osecret")
        peer.close.assert_called_once()


class ReservationTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root, self.ledger_id = Path(temp.name), str(uuid.uuid4())
        self.primary, self.mirror = self.root / "ledger", self.root / "audit"
        paths = (self.primary, self.mirror)
        self.header = launch.encode({"formatVersion": 1, "ledgerId": self.ledger_id})
        for path in paths:
            path.write_bytes(self.header)
        self.lock = self.root / "lock"
        self.lock.touch()
        self.record = {"attemptId": str(uuid.uuid4()), "generation": "1", "previousClosure": "genesis"}
        self.digest = "a" * 64
        self.reservation = {"event": "RESERVED", "previous": launch.sha(self.header),
                            "attemptId": self.record["attemptId"], "generation": "1",
                            "authoritySha256": self.digest, "claimId": str(uuid.uuid4())}
        custody = patch.object(launch, "protected", side_effect=lambda path, **_: path.lstat())
        custody.start()
        self.addCleanup(custody.stop)

    def reserve(self):
        launch.append_event(self.primary, self.mirror, self.header, self.reservation)

    def claim(self, record=None, digest=None):
        return launch.claim(self.primary, self.mirror, self.ledger_id, record or self.record, digest or self.digest,
                            require_reservation=True)

    def test_no_reservation_no_claim(self):
        with self.assertRaisesRegex(launch.Refusal, "CLOSURE_PENDING"):
            self.claim()

    def test_mismatched_digest_attempt_and_generation(self):
        self.reserve()
        for record, digest, reason in ((self.record, "b" * 64, "AUTHORITY_MISMATCH"),
                                      ({**self.record, "generation": "2"}, self.digest, "AUTHORITY_MISMATCH"),
                                      ({**self.record, "attemptId": str(uuid.uuid4())}, self.digest, "CLOSURE_PENDING")):
            with self.subTest(reason=reason), self.assertRaisesRegex(launch.Refusal, reason):
                self.claim(record, digest)
        self.assertEqual(self.claim()[0], self.reservation["claimId"])
        with self.assertRaisesRegex(launch.Refusal, "ATTEMPT_CONSUMED"):
            self.claim()

    def test_concurrent_reserved_consumption(self):
        self.reserve()
        ctx = multiprocessing.get_context("fork")
        results = ctx.Queue()

        def contender():
            with self.lock.open("rb") as lock:
                fcntl.flock(lock, fcntl.LOCK_EX)
                try:
                    self.claim()
                    results.put("claimed")
                except launch.Refusal as failure:
                    results.put(str(failure))

        workers = [ctx.Process(target=contender) for _ in range(3)]
        for worker in workers:
            worker.start()
        try:
            self.assertEqual(sorted(results.get(timeout=8) for _ in workers), ["ATTEMPT_CONSUMED"] * 2 + ["claimed"])
        finally:
            for worker in workers:
                worker.join(3)
                if worker.is_alive():
                    worker.kill()
                    worker.join(3)

    def test_partial_reservation_copy_loss_remains_unavailable(self):
        self.reserve()
        self.mirror.write_bytes(self.header)
        with self.assertRaisesRegex(launch.Refusal, "CONSUMPTION_UNAVAILABLE"):
            self.claim()

    def test_closed_unlaunched_attempt_cannot_be_replayed(self):
        self.reserve()
        raw, (_, active, _, _, previous) = launch.read_ledgers(self.primary, self.mirror, self.ledger_id)
        receipt = {"event": "CLOSED", "attemptId": active["attemptId"], "claimId": active["claimId"],
                   "previous": previous, "closureSha256": "b" * 64}
        launch.append_event(self.primary, self.mirror, raw, receipt)
        with self.assertRaisesRegex(launch.Refusal, "ATTEMPT_CONSUMED"):
            self.claim()

    def test_new_reservation_requires_prior_closure_and_one_winner(self):
        attempt = Mock(id=self.record["attemptId"], record={**self.record, "current": "empty", "target": "1"},
                       digest=self.digest, before=0)
        attempt.target = {"schema": "releasefixture"}
        attempt.ledger.side_effect = lambda: ((self.primary, self.mirror, self.ledger_id),
                                              *launch.read_ledgers(self.primary, self.mirror, self.ledger_id))
        db = attempt.database.return_value
        db.direct_grants.return_value = set()
        attempt.evidence.return_value = ({"targetReference": {"custodians": ["root@localhost"]}}, {})
        (self.root / "containment").mkdir()
        with patch.object(launch, "ROOT", self.root), patch.object(launch, "AUDIT", self.root), patch.object(
                launch, "Deadline"):
            reserved = launch.encode(self.reservation)
            claimed = launch.encode({**self.reservation, "event": "CLAIMED", "previous": launch.sha(reserved)})
            final = launch.encode(launch.closed_event(self.reservation, launch.sha(claimed), "0" * 64))
            capacity = len(self.header + reserved + claimed + final)
            with patch.object(launch, "MAX_LEDGER", capacity - 1), self.assertRaisesRegex(
                    launch.Refusal, "CONSUMPTION_UNAVAILABLE"):
                dba.reserve(attempt)
            self.assertEqual(list((self.root / "containment").iterdir()), [])
            self.assertEqual(self.primary.read_bytes(), self.header)
            attempt.prior_closure.reset_mock()
            with patch.object(launch, "MAX_LEDGER", capacity):
                dba.reserve(attempt)
            attempt.prior_closure.assert_called_once_with("genesis")
            with self.assertRaisesRegex(launch.Refusal, "CLOSURE_PENDING"):
                dba.reserve(attempt)

    def test_claim_keeps_room_for_its_mandatory_closure(self):
        self.reserve()
        raw = self.primary.read_bytes()
        claim = {**self.reservation, "event": "CLAIMED", "previous": launch.sha(launch.encode(self.reservation))}
        tail = launch.closed_event(claim, launch.sha(launch.encode(claim)), "b" * 64)
        capacity = len(raw + launch.encode(claim) + launch.encode(tail))
        with patch.object(launch, "MAX_LEDGER", capacity - 1), self.assertRaisesRegex(
                launch.Refusal, "CONSUMPTION_UNAVAILABLE"):
            self.claim()
        self.assertEqual(self.primary.read_bytes(), raw)
        self.assertEqual(self.mirror.read_bytes(), raw)
        with patch.object(launch, "MAX_LEDGER", capacity):
            self.claim()
            claimed = raw + launch.encode(claim)
            launch.synchronize_closure(self.primary, self.mirror, claimed, tail, lambda: None)
        self.assertEqual(self.primary.read_bytes(), claimed + launch.encode(tail))
        self.assertEqual(self.mirror.read_bytes(), self.primary.read_bytes())

    def test_false_closure_does_not_append_closed(self):
        self.reserve()
        attempt = Mock(id=self.record["attemptId"], before=0, after=1, record={"current": "empty", "target": "1"})
        raw, (_, active, _, _, previous) = launch.read_ledgers(self.primary, self.mirror, self.ledger_id)
        with patch.object(dba, "containment_context", return_value=(
            (self.primary, self.mirror, self.ledger_id), raw, active, previous, {}, Mock(), time.time() - 3
        )), patch.object(launch, "boottime", time.monotonic), patch.object(
            launch, "ledger_paths", return_value=(self.primary, self.mirror, self.ledger_id)
        ), patch.object(dba, "independent", return_value={"details": {
            "claimId": active["claimId"], "checkpoint": "1", "outcome": "applied", "transition": "none"}}):
            with self.assertRaisesRegex(launch.Refusal, "CLOSURE_PENDING"):
                dba.close(attempt)
        self.assertEqual(self.primary.read_bytes(), raw)

    def test_matching_closure_requires_live_fence_and_both_durable_receipts(self):
        from test_fu02 import closure_attempt, closure_evidence

        identity = dba.event_identity(self.reservation)
        target = {"targetReference": "db", "targetEpoch": "c" * 64, "schema": "release",
                  "principal": "migrator@127.0.0.1"}
        attempt = closure_attempt(self.root, identity, target, current="empty")
        self.reservation.update(identity)
        self.reserve()
        raw, _ = launch.read_ledgers(self.primary, self.mirror, self.ledger_id)
        db = Mock()
        db.direct_grants.return_value = set()
        attempt.database = Mock(return_value=db)
        attempt.checkpoint = Mock(return_value=("b" * 64, []))
        attempt.prior_closure = Mock()
        records = {"targetReference": {"custodians": ["root@localhost"]},
                   "checkpointVerification": {"schemaBefore": "b" * 64, "history": []}}
        attempt.evidence = Mock(return_value=(records, {}))
        (self.root / "closures").mkdir()
        envelope = closure_evidence(attempt, identity, "empty", "unchanged", "b" * 64, [])
        with patch.object(launch, "boottime", time.monotonic), patch.object(launch, "ROOT", self.root), patch.object(
            launch, "AUDIT", self.root), patch.object(
            launch, "ledger_paths", return_value=(self.primary, self.mirror, self.ledger_id)
        ):
            with patch.object(dba, "sync_directory", side_effect=OSError("denial sync")), self.assertRaisesRegex(
                    OSError, "denial sync"):
                dba.close(attempt)
            attempt.database.assert_not_called()
            self.assertEqual(self.primary.read_bytes(), raw)
            self.assertEqual(list((self.root / "closures").iterdir()), [])
            db.fence.side_effect = launch.Refusal("WRITER_FENCE_UNPROVED")
            with self.assertRaisesRegex(launch.Refusal, "WRITER_FENCE_UNPROVED"):
                dba.close(attempt)
            self.assertEqual(self.primary.read_bytes(), raw)
            db.fence.side_effect = None
            dba.close(attempt)
            saved, (_, outstanding, _, receipt, _) = launch.read_ledgers(self.primary, self.mirror, self.ledger_id)
            self.assertIsNone(outstanding)
            self.assertEqual(saved, self.mirror.read_bytes())
            intent = dba.read_closure_intent(attempt.id)
            self.assertEqual(receipt, intent.digest)
            self.assertEqual(dba.committed_closure(intent, saved)["independentReview"], envelope["details"])

    def test_active_invalidation_marker_is_created_once(self):
        self.reserve()
        for name in ("invalidated",):
            (self.root / name).mkdir()
        with patch.object(launch, "AUDIT", self.root), patch.object(launch, "ledger_paths",
                return_value=(self.primary, self.mirror, self.ledger_id)):
            dba.invalidate(self.record["attemptId"])
            dba.invalidate(self.record["attemptId"])
            with self.assertRaisesRegex(launch.Refusal, "AUTHORITY_MISMATCH"):
                launch.assert_not_invalidated(self.record["attemptId"])


class IndependentPolicy(unittest.TestCase):
    def setUp(self):
        self.scripts = [(SCRIPTS.parents[2] / "src/main/resources/db" / policy.relative(p.script)).read_bytes()
                        for p in policy.CHECKPOINTS]

    def test_all_ordered_checkpoints_and_trigger_inventory(self):
        self.assertEqual(len(policy.CHECKPOINTS), 27)
        self.assertEqual(policy.VERSIONS[-1], "20261227.05")
        self.assertEqual(len(policy.trigger_bodies(self.scripts)), 11)
        for rank, version in enumerate(policy.VERSIONS[1:], 1):
            with self.subTest(version=version):
                self.assertEqual(policy.ranks(policy.VERSIONS[rank - 1], version), (rank - 1, rank))
                self.assertEqual(policy.ranks(version, version), (rank, rank))
                self.assertIn(("`release`.`flyway_schema_history`", "UPDATE", "installed_rank"),
                              policy.grants("release", rank - 1, rank))
                self.assertNotIn(("`release`.`flyway_schema_history`", "UPDATE", "installed_rank"),
                                 policy.grants("release", rank, rank))
        with self.assertRaisesRegex(launch.Refusal, "INVALID_CHECKPOINT"):
            policy.ranks("empty", "2")

    def test_historical_seal_is_never_new_authority(self):
        record = {**dict.fromkeys(launch.BINDINGS + launch.EVIDENCE, "fixture"),
                  **dict.fromkeys((k for k in launch.BINDINGS if k.endswith("Sha256")), "a" * 64),
                  "formatVersion": 1, "state": "RESERVED", "attemptId": str(uuid.uuid4()), "generation": "1",
                  "current": "20261213.03", "target": "20261213.04", "migrationsSha256": launch.HISTORICAL_22}
        self.assertEqual(record, launch.reservation(launch.encode(record), historical_seal=True))
        with self.assertRaises(launch.Refusal):
            launch.reservation(launch.encode(record))
        with self.assertRaises(launch.Refusal):
            launch.reservation(launch.encode({**record, "target": "20261227.01"}), historical_seal=True)
        with self.assertRaises(launch.Refusal):
            policy.ranks("20261213.04", "20261227.02")

    def test_upgrade_windows_and_locked_definer(self):
        for rank in range(23, 28):
            before = policy.grants("db", rank - 1)
            active = policy.grants("db", rank - 1, rank)
            self.assertTrue(before < active)
            self.assertEqual(("*.*", "SUPER", None) in active, rank == 23)
            self.assertFalse(any(s.endswith(".*") for s, _, _ in policy.grants("db", rank)))
            self.assertTrue(all(not s.endswith(".*") or r == "SUPER" for s, r, _ in active))
        runtime = policy.restricted_runtime("db")
        self.assertFalse(any("chat_evidence_audit" in s and r != "INSERT" for s, r, c in runtime))
        self.assertFalse(any(r == "SELECT" and c in ("original_type", "original_content") for s, r, c in runtime))

    def test_known_checksum_and_reject_incomplete_history(self):
        row = [1, "1", "init", "SQL", "V1__init.sql", 165154437, "user", "2026-12-22 00:00:00", 2, 1]
        policy.history_prefix([row], 1, self.scripts)
        for index, corrupt in ((0, 2), (1, "2"), (2, "other"), (3, "BASELINE"), (4, "other"), (5, 0),
                               (6, None), (7, None), (8, -1), (9, 0)):
            changed = row.copy()
            changed[index] = corrupt
            with self.subTest(index=index), self.assertRaisesRegex(launch.Refusal, "INVALID_HISTORY"):
                policy.history_prefix([changed], 1, self.scripts)

    def test_grant_exactness_and_rejection(self):
        marker = " TO `migrator`@`localhost`"
        lines = [f"GRANT USAGE ON *.*{marker}",
                 f"GRANT INSERT, UPDATE (`installed_rank`), SELECT ON `release`.`flyway_schema_history`{marker}"]
        expected = mysql.grant_atoms(lines, "migrator@localhost")
        self.assertEqual(len(expected), 3)
        for prohibited in (lines[-1] + " WITH GRANT OPTION", f"GRANT PROXY ON ''@''{marker}",
                           f"GRANT `another_role`@`localhost`{marker}"):
            with self.subTest(prohibited=prohibited), self.assertRaisesRegex(launch.Refusal, "INVALID_GRANTS"):
                mysql.grant_atoms([*lines, prohibited], "migrator@localhost")

    def test_evidence_custody_scope_expiry_and_fixture_classification(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "report.json"
            now = datetime.now(timezone.utc).replace(microsecond=0)
            stamp = lambda value: value.isoformat().replace("+00:00", "Z")
            record = {"formatVersion": 1, "kind": "genesis", "classification": dba.QUALIFIED,
                      "scopeSha256": "a" * 64, "observedAt": stamp(now - timedelta(seconds=2)),
                      "validUntil": stamp(now + timedelta(seconds=30)), "details": {"targetReference": "test"}}
            with patch.object(launch, "protected", side_effect=lambda path: path.lstat()):
                path.write_bytes(launch.encode(record))
                self.assertEqual(dba.independent(path, "a" * 64, "genesis", {"targetReference"}), record["details"])
                for change in ({"scopeSha256": "b" * 64}, {"classification": "fixture"},
                               {"validUntil": stamp(now - timedelta(seconds=1))}, {"details": {}}):
                    path.write_bytes(launch.encode({**record, **change}))
                    with self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                        dba.independent(path, "a" * 64, "genesis", {"targetReference"})
                path.unlink()
                with self.assertRaises(FileNotFoundError):
                    dba.independent(path, "a" * 64, "genesis", {"targetReference"})

    def test_malformed_or_wrong_target(self):
        record = {"targetEpoch": "a" * 64, "current": "empty"}
        approval = {"environment": "qualify", "targetReference": "db", "schema": "fixture", "current": "empty",
                    "principal": "runner@localhost", "trustSha256": "b" * 64}
        target = {**approval, "checkpoint": "empty", "targetEpoch": "a" * 64, "serverUuid": str(uuid.uuid4()),
                  "port": "3306", "endpoint": "127.0.0.1", "hostname": "db.test", "datadir": "/var/mysql/",
                  "sqlMode": "STRICT_TRANS_TABLES", "version": "8.4.13", "distribution": "MySQL Community Server - GPL",
                  "compileOs": "Linux", "architecture": "x86_64", "hostEvidence": "host", "storageEvidence": "volume"}
        dba.validate_enrollment(approval, target, record)
        for discrepancy in ({"targetEpoch": "c" * 64}, {"port": "03306"}, {"endpoint": "127.1"},
                            {"datadir": "/var/mysql/../db/"}, {"architecture": "arm64"}, {"schema": "other"}):
            with self.subTest(discrepancy=discrepancy), self.assertRaises(launch.Refusal):
                dba.validate_enrollment(approval, {**target, **discrepancy}, record)

    def test_unknown_session_is_fenced_without_killing_an_unverified_connection(self):
        db = mysql.Database.__new__(mysql.Database)
        db.migrator, db.schema, db.ingress = "runner@localhost", "release", "127.0.0.1"
        db.lock, db.raw = Mock(), Mock()
        db.sessions = Mock(return_value=[[44, "runner", "127.0.0.1:4545", "release", "Query"]])
        with self.assertRaisesRegex(launch.Refusal, "UNEXPECTED_SESSION"):
            db.drain([])
        db.lock.assert_called_once()
        db.raw.assert_not_called()

    def test_independent_verifier_requires_database_and_checkpoint_before_attesting(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            (directory / "password").write_text("test-fixture")
            attempt = Mock(id=str(uuid.uuid4()), digest="a" * 64, before=0, after=1, directory=directory)
            attempt.target = {"schema": "releasefixture"}
            def evidence(*, include_fence, validity):
                self.assertTrue(include_fence)
                validity.append(time.time() + 10)
                return ({"targetReference": {"custodians": ["root@localhost"], "tlsLeafSha256": "b" * 64},
                         "checkpointVerification": {}}, {"openssl": "/openssl", "opensslSha256": "c" * 64})
            attempt.evidence.side_effect = evidence
            db = attempt.database.return_value
            db.direct_grants.return_value = policy.grants("releasefixture", 0, 1)
            with patch.object(launch, "AUDIT", directory), patch.object(launch, "Deadline"), patch.object(
                dba, "CredentialDeadline", return_value=Mock()
            ), patch.object(
                launch, "protected", side_effect=lambda path: path.lstat()
            ), patch.object(launch, "assert_credential_lease"), patch.object(
                launch, "reservation", return_value={"attemptId": attempt.id}), patch.object(
                dba, "Attempt", return_value=attempt
            ):
                response = dba.verify(b"fixture-reservation")
                self.assertEqual(launch.decode(response), {"authoritySha256": attempt.digest, "formatVersion": 1,
                                                           "verified": sorted(launch.EVIDENCE)})
                attempt.active.assert_called_once_with("RESERVED")
                self.assertTrue(attempt.database.call_args.kwargs["observer"])
                self.assertEqual(db.fence.call_count, 2)
                db.migration_tls.assert_called_once()
                db.direct_grants.return_value = set()
                with self.assertRaisesRegex(launch.Refusal, "INVALID_GRANTS"):
                    dba.verify(b"fixture-reservation")
                db.direct_grants.return_value = policy.grants("releasefixture", 0, 1)
                attempt.checkpoint.side_effect = launch.Refusal("INVALID_SCHEMA")
                with self.assertRaisesRegex(launch.Refusal, "INVALID_SCHEMA"):
                    dba.verify(b"fixture-reservation")


if __name__ == "__main__":
    unittest.main(verbosity=2)

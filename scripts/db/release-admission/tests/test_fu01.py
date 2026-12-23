"""Focused IR01 regressions. External host and client calls are substituted where marked."""

from contextlib import ExitStack, nullcontext
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import sys
import tempfile
import time
import unittest
from unittest.mock import Mock, patch
import uuid

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import database
import launch
import operations as authority


def stamp(moment):
    return moment.strftime("%Y-%m-%dT%H:%M:%SZ")


class ProductionFactory(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(dir="/private/tmp")
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.attempt = authority.Attempt.__new__(authority.Attempt)
        self.attempt.id = str(uuid.uuid4())
        self.attempt.target = {
            "schema": "fixture", "principal": "migrator@127.0.0.1", "datadir": str(self.root) + "/",
            "targetEpoch": "b" * 64, "serverUuid": str(uuid.uuid4()), "endpoint": "127.0.0.1",
            "port": "3306", "sqlMode": "STRICT_TRANS_TABLES",
        }
        (self.root / "auto.cnf").write_text("server-uuid=" + self.attempt.target["serverUuid"] + "\n")
        self.configuration = {"admin": "dba@localhost", "observer": "observer@localhost", "ingress": "127.0.0.1",
                              "socket": str(self.root / "socket"), "client": "/qualified/client",
                              "clientSha256": "a" * 64, "serverSha256": "a" * 64}
        self.elapsed = 50
        self.query_callback = lambda: None
        self.transport_calls = []
        stack = self.enterContext(ExitStack())
        stack.enter_context(patch.object(launch, "ROOT", self.root))
        stack.enter_context(patch.object(launch, "AUDIT", self.root))
        stack.enter_context(patch.object(launch, "boottime", side_effect=lambda: self.elapsed))
        stack.enter_context(patch.object(database, "file_digest", return_value="a" * 64))
        stack.enter_context(patch.object(database, "connect_epoch", return_value=(23, "b" * 64)))
        stack.enter_context(patch.object(database, "mysql_process", return_value="b" * 64))
        stack.enter_context(patch.object(database.os, "readlink", return_value="/qualified/mysqld"))
        stack.enter_context(patch.object(database, "bounded_command", side_effect=self.transport))

    def transport(self, argv, _work, query, _limit, remaining, **_kwargs):
        self.transport_calls.append((argv, query, remaining()))
        self.query_callback()
        user = next(option.split("=")[1] for option in argv if str(option).startswith("--user="))
        user += "@localhost"
        header = launch.encode([user, "NONE", None, ""])
        if b"@@server_uuid" in query:
            observed = [user, "NONE", None, self.attempt.target["serverUuid"], 3306, "8.4.13",
                        "MySQL Community Server - GPL", "Linux", "x86_64", str(self.root) + "/",
                        self.configuration["socket"], "STRICT_TRANS_TABLES", "STRICT_TRANS_TABLES",
                        0, 1, 1, "ROW", "ROW", 0, "", 0, "OFF", 1, 1, "+00:00", "InnoDB"]
            return header + launch.encode(observed)
        return header + b'["observation"]\n'

    def test_factory_constructs_actual_database_in_both_modes_and_propagates_shorter_deadline(self):
        deadline = Mock()
        deadline.remaining.return_value = 4
        for observer in (True, False):
            with self.subTest(observer=observer):
                client = self.attempt.database(self.configuration, deadline, observer=observer)
                self.assertIs(type(client), database.Database)
                self.assertEqual(client.admin, self.configuration["observer" if observer else "admin"])
                self.assertEqual(client.rows("SELECT JSON_ARRAY('observation')"), [["observation"]])
        self.assertEqual(len(self.transport_calls), 4)
        self.assertTrue(all(remaining == 4 for _, _, remaining in self.transport_calls))

    def test_factory_expires_during_observation_and_discards_response(self):
        self.query_callback = lambda: setattr(self, "elapsed", 141)
        with self.assertRaisesRegex(launch.Refusal, "DATABASE_OBSERVATION_UNAVAILABLE"):
            self.attempt.database(self.configuration, observer=True)
        self.assertEqual(len(self.transport_calls), 1)

    def test_invalidation_during_query_prevents_consuming_response_and_later_queries(self):
        marker = self.root / "invalidated" / self.attempt.id
        marker.parent.mkdir()
        deadline = Mock()
        deadline.remaining.return_value = 4
        client = self.attempt.database(self.configuration, deadline)
        self.query_callback = lambda: marker.touch()
        with self.assertRaisesRegex(launch.Refusal, "AUTHORITY_MISMATCH"):
            client.rows("SELECT JSON_ARRAY('observation')")
        with self.assertRaisesRegex(launch.Refusal, "AUTHORITY_MISMATCH"):
            client.rows("SELECT JSON_ARRAY('observation')")
        self.assertEqual(len(self.transport_calls), 2)

    def test_query_failure_and_epoch_change_never_return_observation(self):
        client = self.attempt.database(self.configuration)
        for side_effect, reason in (([OSError("transport")], "DATABASE_OBSERVATION_UNAVAILABLE"),
                                    ([launch.Refusal("DEADLINE_EXPIRED")], "DEADLINE_EXPIRED")):
            with patch.object(database, "bounded_command", side_effect=side_effect), self.assertRaisesRegex(
                    launch.Refusal, reason):
                client.rows("SELECT JSON_ARRAY('observation')")
        with patch.object(database, "mysql_process", side_effect=["b" * 64, "c" * 64]), self.assertRaisesRegex(
                launch.Refusal, "INVALID_TARGET"):
            client.rows("SELECT JSON_ARRAY('observation')")


class VisibilityProof(unittest.TestCase):
    def setUp(self):
        self.db = database.Database.__new__(database.Database)
        self.db.admin, self.db.dba, self.db.schema = "observer@localhost", "dba@localhost", "release"

    def inventory(self, before, after=None, *, actor=None, schema=None, observed=()):
        identity = [launch.encode([actor or self.db.admin, "NONE", None, "", 23, schema, 0, 1]).decode().strip()]
        return [identity, *before, ['["inventory begin"]'], *observed, ['["inventory end"]'],
                *(before if after is None else after), identity.copy()]

    def test_filtered_process_inventory_refuses_before_using_empty_rows(self):
        self.db._query = Mock(return_value=self.inventory([["GRANT SELECT ON `release`.* TO `observer`@`localhost`"]]))
        self.db.rows = Mock(return_value=[])
        with self.assertRaisesRegex(launch.Refusal, "INCOMPLETE_VISIBILITY"):
            self.db.sessions()
        self.db.rows.assert_not_called()

    def test_process_privilege_drift_after_read_refuses_inventory(self):
        self.db._query = Mock(return_value=self.inventory(
            [["GRANT PROCESS ON *.* TO `observer`@`localhost`"]],
            [["GRANT USAGE ON *.* TO `observer`@`localhost`"]],
        ))
        self.db.rows = Mock(return_value=[])
        with self.assertRaisesRegex(launch.Refusal, "INCOMPLETE_VISIBILITY"):
            self.db.sessions()
        self.db._query.assert_called_once()
        self.db.rows.assert_not_called()

    def test_metadata_observer_cannot_have_ddl_or_incomplete_privileged_view(self):
        actor = "`dba`@`localhost`"
        complete = [[f"GRANT SELECT, TRIGGER, EVENT ON `release`.* TO {actor}"],
                    [f"GRANT SHOW_ROUTINE ON *.* TO {actor}"]]
        for incomplete in (
            [[f"GRANT SELECT, EVENT ON `release`.* TO {actor}"], complete[1]],
            [complete[0]],
            [[f"GRANT SELECT, TRIGGER, EVENT ON `release`.`users` TO {actor}"], complete[1]],
        ):
            with self.subTest(grants=incomplete):
                self.db._query = Mock(return_value=self.inventory(incomplete, actor=self.db.dba, schema=self.db.schema))
                with self.assertRaisesRegex(launch.Refusal, "INCOMPLETE_VISIBILITY"):
                    self.db.empty_schema()
        self.db._query = Mock(return_value=self.inventory(
            [["GRANT PROCESS ON *.* TO `observer`@`localhost`"],
             ["GRANT TRIGGER, SELECT ON `release`.* TO `observer`@`localhost`"]]))
        with self.assertRaisesRegex(launch.Refusal, "INVALID_GRANTS"):
            self.db.sessions()


class SupportingReceipts(unittest.TestCase):
    def setUp(self):
        self.directory = self.enterContext(tempfile.TemporaryDirectory())
        self.root = Path(self.directory)
        self.enterContext(patch.object(launch, "AUDIT", self.root))
        self.enterContext(patch.object(launch, "protected", side_effect=lambda path: path.lstat()))
        self.attempt = Mock(digest="a" * 64)
        self.attempt.record = {"attemptId": str(uuid.uuid4()), "generation": "8", "targetReference": "target",
                               "targetEpoch": "b" * 64, "current": "1", "target": "2",
                               "approvalSha256": "c" * 64, "artifactSha256": "d" * 64, "migrationsSha256": "e" * 64,
                               "trustSha256": "f" * 64, "launcherSha256": "1" * 64, "recoveryPoint": "recovery",
                               "previousClosure": "2" * 64}
        self.attempt.target = {"hostname": "db.example.invalid", "endpoint": "127.0.0.1", "port": "3306",
                               "serverUuid": str(uuid.uuid4()), "principal": "migrator@127.0.0.1"}
        self.attempt.id = self.attempt.record["attemptId"]
        self.attempt.directory = self.root
        self.now = datetime.now(timezone.utc).replace(microsecond=0)
        self.enterContext(patch.object(authority.time, "time", return_value=self.now.timestamp() + 0.5))
        self.scope = {k: v for k, v in self.attempt.record.items() if k not in {"trustSha256", "launcherSha256"}}
        self.scope["authoritySha256"] = self.attempt.digest

    def make(self, kind, producer, data, *, store_kind=None, **overrides):
        receipt = {"formatVersion": 1, "kind": kind, "classification": authority.QUALIFIED,
                   "producer": producer, "scope": self.scope, "observedAt": stamp(self.now - timedelta(seconds=2)),
                   "validUntil": stamp(self.now + timedelta(seconds=60)), "details": data, **overrides}
        raw = launch.encode(receipt)
        digest = launch.sha(raw)
        directory = self.root / "evidence" / (store_kind or kind)
        directory.mkdir(parents=True, exist_ok=True)
        (directory / digest).write_bytes(raw)
        return digest

    def admission(self, *, alternate=None, changes=None, **overrides):
        records = {
            "ownerAuthorization": {}, "independentReview": {}, "phasePolicy": {"grantsSha256": "6" * 64},
            "checkpointVerification": {"schemaBefore": "3" * 64, "history": [[1, "editable fixture"]]},
            "recoveryPoint": {"archiveSha256": "4" * 64},
            "targetReference": {"tlsCaPemSha256": "5" * 64, "tlsLeafSha256": "8" * 64,
                                "custodians": ["dba@localhost"]},
            "launcherQualification": {}, "admissionFence": {},
        }
        cp = records["checkpointVerification"]
        captured = {"archiveSha256": "4" * 64, "checkpoint": "1", "schemaSha256": cp["schemaBefore"],
                    "historySha256": launch.sha(launch.encode(cp["history"]))}

        def store(kind, producer, details):
            if alternate == kind:
                return self.make(kind, producer, {**details, **(changes or {})}, **overrides)
            return self.make(kind, producer, details)

        records["ownerAuthorization"]["recordSha256"] = store(
            "ownerDecision", "owner", {"decision": "approved", "approvalSha256": "c" * 64})
        records["independentReview"]["recordSha256"] = store(
            "sourceReview", "independent-reviewer", {"decision": "accepted", "grantsSha256": "6" * 64})
        restoration = store("restoration", "independent-recovery-reviewer", {**captured, "result": "verified",
                            "isolated": True, "restoredTargetReference": "other", "restoredTargetEpoch": "7" * 64})
        records["recoveryPoint"].update(restorationSha256=restoration, recoveryRecordSha256=store(
            "recovery", "recovery-custodian", {**captured, "result": "usable", "encrypted": True,
                                              "restorationSha256": restoration}))
        records["targetReference"]["tlsQualificationSha256"] = store("tlsQualification", "independent-reviewer", {
            "result": "passed", "hostname": self.attempt.target["hostname"], "endpoint": self.attempt.target["endpoint"],
            "port": self.attempt.target["port"], "serverUuid": self.attempt.target["serverUuid"], "tlsCaPemSha256": "5" * 64,
            "principal": self.attempt.target["principal"],
            "trustSha256": "f" * 64, "leafSha256": "8" * 64, "correctPeerAccepted": True, "wrongCaRejected": True,
            "wrongHostnameRejected": True, "wrongTargetRejected": True})
        for kind in ("linuxAmd64", "emergency", "capacity"):
            records["launcherQualification"][kind + "Sha256"] = store(
                kind, "independent-reviewer", {"result": "passed", "profileSha256": "1" * 64})
        records["admissionFence"]["fenceRecordSha256"] = store(
            "writerFence", "independent-dba", {"result": "fenced", "custodians": ["dba@localhost"], "grantsSha256": "6" * 64})
        return records

    def test_valid_receipts_propagate_freshness_into_credential_lease(self):
        expiry = []
        authority.admission_support(self.attempt, self.admission(), expiry)
        self.assertEqual(expiry, [(self.now + timedelta(seconds=60)).timestamp()] * 9)

    def test_rehashed_wrong_scope_producer_and_aged_receipts_are_rejected(self):
        for overrides in ({"scope": {**self.scope, "generation": "7"}},
                          {"scope": {**self.scope, "previousClosure": "e" * 64}},
                          {"scope": {**self.scope, "artifactSha256": "f" * 64}},
                          {"scope": {**self.scope, "targetEpoch": "d" * 64}},
                          {"classification": "fixture"},
                          {"validUntil": stamp(self.now - timedelta(seconds=1))},
                          {"observedAt": stamp(self.now + timedelta(seconds=1))}):
            with self.subTest(overrides=overrides), self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                authority.admission_support(self.attempt, self.admission(alternate="restoration", **overrides), [])

    def test_rehashed_recovery_and_tls_receipt_mismatches_are_rejected(self):
        for kind, change in (
            ("restoration", {"archiveSha256": "f" * 64}), ("restoration", {"checkpoint": "2"}),
            ("restoration", {"isolated": False}), ("restoration", {"restoredTargetEpoch": "b" * 64}),
            ("restoration", {"restoredTargetReference": "target"}), ("restoration", {"result": "failed"}),
            ("recovery", {"encrypted": False}), ("recovery", {"restorationSha256": "a" * 64}),
            ("tlsQualification", {"hostname": "wrong.example.invalid"}), ("tlsQualification", {"wrongCaRejected": False}),
            ("tlsQualification", {"wrongHostnameRejected": False}), ("tlsQualification", {"wrongTargetRejected": False}),
            ("tlsQualification", {"tlsCaPemSha256": "e" * 64}), ("tlsQualification", {"wrongTargetRejected": 1}),
        ):
            with self.subTest(kind=kind, change=change), self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                authority.admission_support(self.attempt, self.admission(alternate=kind, changes=change), [])

    def test_opaque_missing_malformed_incomplete_and_wrong_producer_receipts_are_rejected(self):
        expected = {"result": "verified", "isolated": True}
        path = self.root / "evidence" / "restoration"
        path.mkdir(parents=True)
        for opaque in (b"arbitrary digest-addressed evidence", b'{"result":"verified","result":"verified"}'):
            name = launch.sha(opaque)
            (path / name).write_bytes(opaque)
            with self.assertRaises((ValueError, launch.Refusal)):
                authority.supporting(self.attempt, name, "restoration", "independent-recovery-reviewer", expected)
        for producer, details in (("runner", expected), ("independent-recovery-reviewer", {"result": "verified"})):
            digest = self.make("restoration", producer, details)
            with self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                authority.supporting(self.attempt, digest, "restoration", "independent-recovery-reviewer", expected)
        with self.assertRaises(FileNotFoundError):
            authority.supporting(self.attempt, "0" * 64, "restoration", "independent-recovery-reviewer", expected)

    def test_closure_requires_prospective_result_quiescence_and_lock_evidence(self):
        active = {"claimId": str(uuid.uuid4()), "attemptId": self.attempt.id,
                  "authoritySha256": self.attempt.digest, "generation": "8"}
        (self.root / "invalidated").mkdir()
        (self.root / "password").touch()
        marker = self.root / "invalidated" / self.attempt.id
        marker.write_bytes(launch.encode({**active, "invalidatedAt": stamp(self.now - timedelta(seconds=10))}))
        settled = {"claimId": active["claimId"], "checkpoint": "2", "outcome": "applied",
                   "schemaSha256": "8" * 64, "historySha256": "7" * 64}
        cp = {"schemaBefore": "3" * 64, "history": []}
        receipt_states = (
            ("serverQuiescenceSha256", "serverQuiescence", "independent-dba",
             {"result": "quiescent", "sessions": 0, "activeTransactions": 0, "preparedTransactions": 0,
              "pendingMetadataLocks": 0}),
            ("loginDenialSha256", "loginDenial", "independent-dba", {"result": "denied",
             "principal": self.attempt.target["principal"], "accountLocked": True, "issuedCredentialRejected": True}),
            ("reconciliationSha256", "reconciliation", "independent-reviewer",
             {"result": "verified", "transition": "prove-existing-reports-unchanged", "prospectiveResult": "verified",
              "beforeSchemaSha256": cp["schemaBefore"], "beforeHistorySha256": launch.sha(launch.encode([]))}),
        )
        review = {**settled, "transition": "prove-existing-reports-unchanged"}
        for key, kind, producer, details in receipt_states:
            review[key] = self.make(kind, producer, {**settled, **details})

        def validate(details, review_offset=-1):
            envelope = {"details": details, "observedAt": stamp(self.now + timedelta(seconds=review_offset))}
            authority.closure_support(self.scope, self.attempt.target["principal"], envelope,
                                      authority.read_denial(active), cp["schemaBefore"], cp["history"], True)

        validate(review)
        for (key, kind, producer, details), change in zip(receipt_states, (
            {"activeTransactions": 1}, {"accountLocked": False}, {"prospectiveResult": "not-applicable"},
        )):
            competing = self.make(kind, producer, {**settled, **details, **change})
            with self.subTest(kind=kind), self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                validate({**review, key: competing})
        for review_offset in (-3, -2):
            with self.subTest(review_offset=review_offset), self.assertRaisesRegex(
                    launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                validate(review, review_offset)
        marker.write_bytes(launch.encode({**active, "invalidatedAt": stamp(self.now)}))
        with self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
            validate(review)


class CredentialLease(unittest.TestCase):
    def setUp(self):
        self.id = str(uuid.uuid4())
        self.frozen = {"identity": {"attemptId": self.id, "claimId": str(uuid.uuid4()), "generation": "1",
                                    "authoritySha256": "a" * 64}, "database": {},
                       "target": {"targetEpoch": "b" * 64, "principal": "migrator@127.0.0.1"},
                       "custodians": ["dba@localhost"], "current": "empty", "next": "1"}
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        (self.root / "containment").mkdir()
        self.enterContext(patch.object(launch, "AUDIT", self.root))
        self.enterContext(patch.object(launch, "protected", side_effect=lambda path, **_: path.lstat()))

    def database_mock(self):
        db = Mock()
        db.retired_state.return_value = "c" * 64
        return db

    def test_expiry_during_lease_and_parent_loss_call_independent_cleanup(self):
        for condition in ("expiry", "parent-loss", "invalidation"):
            reader, writer = os.pipe()
            try:
                os.close(writer)
                deadline = Mock()
                deadline.remaining.return_value = 0.1
                if condition == "expiry":
                    deadline.remaining.side_effect = launch.Refusal("DEADLINE_EXPIRED")
                checked = launch.Refusal("AUTHORITY_MISMATCH") if condition == "invalidation" else None
                with patch.object(launch, "assert_not_invalidated", side_effect=checked), patch.object(
                        authority, "finish_lease") as cleanup:
                    authority.watch_lease(self.frozen, deadline, reader)
                cleanup.assert_called_once_with(self.frozen)
            finally:
                os.close(reader)

    def test_guarded_failed_activation_retirement_runs_before_waiting_on_sessions(self):
        db = self.database_mock()
        db.drain.side_effect = launch.Refusal("UNEXPECTED_SESSION")
        with patch.object(authority, "retain_denial") as mark, patch.object(authority, "database_client",
                return_value=db):
            with self.assertRaisesRegex(launch.Refusal, "UNEXPECTED_SESSION"):
                authority.drain_contained(self.frozen, authority.deny_lease(self.frozen))
        mark.assert_called_once_with(self.frozen["identity"])
        self.assertEqual([call[0] for call in db.method_calls if call[0] != "retired_state"],
                         ["lock", "retire_login", "drain"])

    def test_lost_marker_write_does_not_prevent_credential_lock_and_rotation(self):
        db = self.database_mock()
        with patch.object(authority, "retain_denial", side_effect=OSError("injected")), patch.object(
                authority, "database_client", return_value=db):
            with self.assertRaises(OSError):
                authority.deny_lease(self.frozen)
        db.retire_login.assert_called_once()

    def test_expired_eligibility_does_not_prevent_lock_drain_and_revoke(self):
        db = self.database_mock()
        order = Mock()
        order.attach_mock(db, "db")
        delayed = Mock(record={"current": "empty", "target": "1"})
        delayed.evidence.side_effect = launch.Refusal("EXTERNAL_EVIDENCE_UNVERIFIED")
        order.attach_mock(delayed.evidence, "expired")
        with patch.object(authority, "closure_ledger", return_value=(None, None)), patch.object(
                authority, "frozen_containment", return_value=self.frozen), patch.object(
                authority, "database_client", return_value=db), patch.object(authority, "retain_denial"), patch.object(
                authority, "Attempt", return_value=delayed):
            with self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                authority.contain(self.id, "empty")
        self.assertEqual([call[0] for call in order.method_calls if call[0] != "db.retired_state"],
                         ["db.lock", "db.retire_login", "db.drain", "db.fence", "db.revoke", "db.fence", "expired"])

    def test_lease_earliest_evidence_deadline_includes_suspension(self):
        elapsed = Mock(side_effect=[0, 3])
        with patch.object(launch, "boottime", elapsed), patch.object(authority.time, "time", return_value=100):
            operation = Mock()
            operation.remaining.return_value = 20
            deadline = authority.CredentialDeadline(operation, 102)
            with self.assertRaisesRegex(launch.Refusal, "DEADLINE_EXPIRED"):
                deadline.remaining()

    def test_publish_activation_failure_runs_cleanup_and_keeps_lease_single_use(self):
        attempt = Mock(id=self.id, digest="a" * 64, record={"expiresAt": stamp(
            datetime.now(timezone.utc) + timedelta(seconds=30))})
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            (root / "containment").mkdir()
            with patch.object(launch, "AUDIT", root), patch.object(launch, "launch_lock", nullcontext), patch.object(
                    launch, "protected", side_effect=lambda path, **_: path.lstat()), patch.object(
                    launch, "publisher_start", return_value="5"), patch.object(launch, "boottime", time.monotonic), patch.object(
                    launch, "Deadline", return_value=Mock(remaining=Mock(return_value=5))), patch.object(
                    authority, "frozen_containment", return_value=self.frozen), patch.object(
                    authority.os, "fork", return_value=123), patch.object(authority.os, "waitpid"), patch.object(
                    authority.select, "select", return_value=([1], [], [])), patch.object(
                    authority.os, "read", return_value=b"R"), patch.object(
                    authority, "activate_and_publish", side_effect=launch.Refusal("INVALID_TARGET")), patch.object(
                    authority, "finish_lease") as cleanup:
                with self.assertRaisesRegex(launch.Refusal, "INVALID_TARGET"):
                    authority.publish(attempt)
                cleanup.assert_called_once_with(self.frozen)
                with self.assertRaises(FileExistsError):
                    authority.publish(attempt)

    def test_supervisor_rejects_earliest_lease_expiry_and_publisher_pid_reuse(self):
        directory = self.enterContext(tempfile.TemporaryDirectory())
        root = Path(directory)
        (root / "containment").mkdir()
        with patch.object(launch, "AUDIT", root), patch.object(launch, "credential_lease_live", return_value=True), patch.object(
                launch, "protected", side_effect=lambda path: path.lstat()), patch.object(
                launch, "boottime", return_value=10), patch.object(launch, "publisher_start", return_value="10"):
            file = launch.credential_lease_path(self.id)
            valid = {"authoritySha256": "a" * 64, "publisherPid": 20, "publisherStart": "10",
                     "wallExpiryNs": time.time_ns() + 100_000_000_000, "elapsedExpiryNs": 20_000_000_000}
            file.write_bytes(launch.encode(valid))
            launch.assert_credential_lease(self.id, "a" * 64)
            for error in ({"elapsedExpiryNs": 9_000_000_000}, {"publisherStart": "1"},
                          {"authoritySha256": "b" * 64}):
                file.write_bytes(launch.encode({**valid, **error}))
                with self.assertRaisesRegex(launch.Refusal, "CREDENTIAL_LEASE_UNAVAILABLE"):
                    launch.assert_credential_lease(self.id, "a" * 64)


if __name__ == "__main__":
    unittest.main(verbosity=2)

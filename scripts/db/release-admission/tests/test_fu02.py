"""Local regression checks for the observation and containment invariants."""
from contextlib import ExitStack
from datetime import datetime, timedelta, timezone
import fcntl
import os
from pathlib import Path
import socket
import tempfile
import time
import unittest
from unittest.mock import Mock, patch
import uuid

import test_fu01 as fixtures

authority, database, launch = fixtures.authority, fixtures.database, fixtures.launch


def closure_attempt(root, identity, target, *, current="1", following="1", previous_closure="genesis", issued_at=None):
    attempt = authority.Attempt.__new__(authority.Attempt)
    attempt.id, attempt.directory = identity["attemptId"], root
    attempt.target = {**dict.fromkeys(authority.TARGET.split(), "fixture"), **target, "formatVersion": 1,
                      "checkpoint": current}
    attempt.enrollment_raw = launch.encode(attempt.target)
    now = datetime.now(timezone.utc)
    attempt.record = {**dict.fromkeys(launch.BINDINGS + launch.EVIDENCE, "fixture"),
                      **dict.fromkeys((key for key in launch.BINDINGS if key.endswith("Sha256")), "a" * 64),
                      "formatVersion": 1, "state": "RESERVED", "attemptId": attempt.id,
                      "generation": identity["generation"], "targetReference": target["targetReference"],
                      "targetEpoch": target["targetEpoch"], "enrollmentSha256": launch.sha(attempt.enrollment_raw),
                      "migrationsSha256": launch.MIGRATIONS, "current": current, "target": following,
                      "recoveryPoint": "backup", "previousClosure": previous_closure,
                      "issuedAt": issued_at or fixtures.stamp(now - timedelta(seconds=20)),
                      "admittedAt": fixtures.stamp(now - timedelta(seconds=19)),
                      "expiresAt": fixtures.stamp(now + timedelta(seconds=60))}
    attempt.raw = launch.encode(attempt.record)
    attempt.digest = launch.sha(attempt.raw)
    identity["authoritySha256"] = attempt.digest
    attempt.before, attempt.after = authority.ranks(current, following)
    return attempt


def closure_evidence(attempt, identity, checkpoint, outcome, schema, history, *, issued=False):
    root = attempt.directory
    now = datetime.now(timezone.utc).replace(microsecond=0)
    denied_at = fixtures.stamp(now - timedelta(seconds=5))
    marker = root / "invalidated" / attempt.id
    marker.parent.mkdir(exist_ok=True)
    marker.write_bytes(launch.encode({**identity, "invalidatedAt": denied_at}))
    scope = authority.evidence_scope(attempt.record, attempt.digest)
    settled = {"claimId": identity["claimId"], "checkpoint": checkpoint, "outcome": outcome,
               "schemaSha256": schema, "historySha256": launch.sha(launch.encode(history))}
    transition = (authority.CHECKPOINTS[attempt.after - 1].prospective or "none") if outcome == "applied" else "none"
    before = history[:-1] if outcome == "applied" else history
    review = {**settled, "transition": transition}
    for key, kind, producer, details in (
        ("serverQuiescenceSha256", "serverQuiescence", "independent-dba",
         {"result": "quiescent", "sessions": 0, "activeTransactions": 0, "preparedTransactions": 0,
          "pendingMetadataLocks": 0}),
        ("loginDenialSha256", "loginDenial", "independent-dba",
         {"result": "denied", "principal": attempt.target["principal"], "accountLocked": True,
          "issuedCredentialRejected": issued}),
        ("reconciliationSha256", "reconciliation", "independent-reviewer",
         {"result": "verified", "transition": transition, "beforeSchemaSha256": schema,
          "beforeHistorySha256": launch.sha(launch.encode(before)),
          "prospectiveResult": "verified" if transition != "none" else "not-applicable"}),
    ):
        record = {"formatVersion": 1, "classification": authority.QUALIFIED, "kind": kind, "producer": producer,
                  "scope": scope, "observedAt": fixtures.stamp(now - timedelta(seconds=3)),
                  "validUntil": fixtures.stamp(now + timedelta(seconds=90)), "details": {**settled, **details}}
        raw = launch.encode(record)
        review[key] = launch.sha(raw)
        directory = root / "evidence" / kind
        directory.mkdir(parents=True, exist_ok=True)
        (directory / review[key]).write_bytes(raw)
    envelope = {"formatVersion": 1, "classification": authority.QUALIFIED, "kind": "closureReview",
                "scopeSha256": attempt.digest, "observedAt": fixtures.stamp(now - timedelta(seconds=2)),
                "validUntil": fixtures.stamp(now + timedelta(seconds=60)), "details": review}
    path = root / "closure-review" / (attempt.id + ".json")
    path.parent.mkdir(exist_ok=True)
    path.write_bytes(launch.encode(envelope))
    return envelope


class Inventory(unittest.TestCase):
    def setUp(self):
        self.db = database.Database.__new__(database.Database)
        self.db.admin, self.db.dba = "observer@localhost", "dba@localhost"
        self.db.schema = "fixture"
        self.proof = fixtures.VisibilityProof()
        self.proof.db = self.db
        self.grants = [["GRANT PROCESS ON *.* TO `observer`@`localhost`"]]

    def test_separate_grant_output_is_not_an_inventory(self):
        self.db._query = Mock(side_effect=[self.grants, [], self.grants])
        with self.assertRaisesRegex(launch.Refusal, "INCOMPLETE_VISIBILITY"):
            self.db.sessions()
        self.db._query.assert_called_once()
        query = self.db._query.call_args.args[0]
        self.assertEqual(query.count("SHOW GRANTS"), 2)
        self.assertIn("CONNECTION_ID()", query)
        self.assertLess(query.index("information_schema.INNODB_TRX"), query.index("information_schema.PROCESSLIST"))

    def test_reconnect_proxy_or_role_change_invalidates_the_inventory(self):
        for actor, role, proxy, connection in (
            (self.db.admin, "NONE", None, 24),
            (self.db.admin, "elevated@localhost", None, 23),
            (self.db.admin, "NONE", "proxy@localhost", 23),
            ("different@localhost", "NONE", None, 23),
        ):
            with self.subTest(actor=actor, role=role, connection=connection):
                rows = self.proof.inventory(self.grants)
                rows[-1] = [launch.encode([actor, role, proxy, "", connection, None, 0, 1]).decode().strip()]
                self.db._query = Mock(return_value=rows)
                with self.assertRaisesRegex(launch.Refusal, "INCOMPLETE_VISIBILITY"):
                    self.db.sessions()

    def test_metadata_reads_own_grants_under_the_grant_table_locks(self):
        actor = self.db.dba
        grants = [["GRANT SELECT, TRIGGER, EVENT ON `fixture`.* TO `dba`@`localhost`"],
                  ["GRANT SHOW_ROUTINE ON *.* TO `dba`@`localhost`"]]
        self.db._query = Mock(return_value=self.proof.inventory(
            grants, actor=actor, schema=self.db.schema, observed=[["[0,0,0,0]"]]))
        self.assertTrue(self.db.empty_schema())
        self.db._query.assert_called_once()
        statement, schema, actor = self.db._query.call_args.args
        self.assertTrue(schema)
        self.assertEqual(actor, self.db.dba)
        self.assertIn("wait_timeout=2, net_write_timeout=2", statement)
        self.assertLess(statement.index("LOCK TABLES"), statement.index("USE `fixture`"))
        self.assertLess(statement.index("SHOW GRANTS"), statement.index("information_schema.TRIGGERS"))
        self.assertGreater(statement.rindex("SHOW GRANTS"), statement.index("information_schema.TRIGGERS"))


class TLSBinding(unittest.TestCase):
    def setUp(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.db = database.Database.__new__(database.Database)
        self.db.target = {"hostname": "db.example.invalid", "endpoint": "127.0.0.1", "port": "3306",
                          "serverUuid": str(uuid.uuid4()), "datadir": "/test/", "version": "8.4.13",
                          "sqlMode": "STRICT_TRANS_TABLES", "schema": "fixture"}
        self.db.work, self.db.client, self.db.schema = root, root / "mysql", "fixture"
        self.db.migrator = "migrator@127.0.0.1"
        self.db.remaining, self.db.epoch = Mock(return_value=5), Mock()
        self.config, self.openssl, self.ca = root / "client.cnf", root / "openssl", root / "ca.pem"
        self.password = b"x" * 64
        self.config.write_bytes(b"[client]\npassword=" + self.password + b"\n")
        self.config.chmod(0o600)
        self.identity = [19, self.db.migrator, "NONE", None, self.db.schema, self.db.target["serverUuid"],
                         3306, "/test/", "8.4.13", "STRICT_TRANS_TABLES", "ROW", 1]
        self.session = b"-----BEGIN SSL SESSION PARAMETERS-----\nQUJD\n-----END SSL SESSION PARAMETERS-----\n"
        self.der = b"\x30 synthetic peer DER from the enrolled parser"
        self.enterContext(patch.object(database, "protected", side_effect=lambda p: p.lstat()))
        self.enterContext(patch.object(database, "read", side_effect=lambda p: p.read_bytes()))
        self.enterContext(patch.object(database, "file_digest", return_value="a" * 64))
        self.enterContext(patch.object(socket, "getaddrinfo", return_value=[(0, 0, 0, "", ("127.0.0.1", 3306))]))

    def observed(self, after=None):
        return (self.session + launch.encode(self.identity) + b"Ssl_cipher\tTEST-CIPHER\n"
                + launch.encode(self.identity if after is None else after))

    def verify(self, expected):
        self.db.migration_tls(self.password, self.config, self.ca, expected, self.openssl, "a" * 64)

    def test_only_peer_from_authenticated_client_satisfies_the_receipt(self):
        with patch.object(database, "bounded_command", side_effect=[self.observed(), self.der]) as command:
            self.verify(launch.sha(self.der))
        args, _, sql = command.call_args_list[0].args[:3]
        self.assertIn("--ssl-mode=VERIFY_IDENTITY", args)
        self.assertIn("--skip-reconnect", args)
        self.assertIn(b"ssl_session_data_print", sql)
        self.assertEqual(command.call_args_list[1].args[2], self.session)
        with patch.object(database, "bounded_command", side_effect=[self.observed(), self.der]):
            with self.assertRaisesRegex(launch.Refusal, "TLS_PEER_MISMATCH"):
                self.verify("b" * 64)

    def test_wrong_target_replaced_connection_and_missing_export_refuse_without_parser(self):
        for raw in (self.observed([20, *self.identity[1:]]),
                    self.observed([*self.identity[:5], str(uuid.uuid4()), *self.identity[6:]]),
                    self.observed().replace(self.session, b"")):
            with self.subTest(raw_length=len(raw)), patch.object(database, "bounded_command", return_value=raw) as command:
                with self.assertRaises(launch.Refusal):
                    self.verify(launch.sha(self.der))
                command.assert_called_once()

    def test_no_certificate_or_bad_fingerprint_refuses(self):
        with patch.object(database, "bounded_command", side_effect=[self.observed(), b""]):
            with self.assertRaisesRegex(launch.Refusal, "TLS_PEER_MISMATCH"):
                self.verify("b" * 64)
        diagnostic = b"No certificate"
        with patch.object(database, "bounded_command", side_effect=[self.observed(), diagnostic]):
            with self.assertRaisesRegex(launch.Refusal, "TLS_PEER_MISMATCH"):
                self.verify(launch.sha(diagnostic))
        with patch.object(database, "bounded_command") as command:
            with self.assertRaises(launch.Refusal):
                self.verify("not-a-digest")
            command.assert_not_called()

    def test_rehashed_tls_receipt_for_other_leaf_or_scope_refuses(self):
        fixture = fixtures.SupportingReceipts()
        self.addCleanup(fixture.doCleanups)
        fixture.setUp()
        for change in ({"changes": {"leafSha256": "9" * 64}},
                       {"scope": {**fixture.scope, "targetReference": "other-target"}},
                       {"scope": {**fixture.scope, "targetEpoch": "9" * 64}}):
            with self.subTest(change=change), self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                authority.admission_support(fixture.attempt, fixture.admission(alternate="tlsQualification", **change), [])


class Containment(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        for name in ("containment", "invalidated", "closures"):
            (self.root / name).mkdir()
        stack = self.enterContext(ExitStack())
        stack.enter_context(patch.object(launch, "ROOT", self.root))
        stack.enter_context(patch.object(launch, "AUDIT", self.root))
        stack.enter_context(patch.object(launch, "protected", side_effect=lambda p, **_: p.lstat()))
        self.id, self.claim = str(uuid.uuid4()), str(uuid.uuid4())
        self.identity = {"attemptId": self.id, "claimId": self.claim, "authoritySha256": "a" * 64, "generation": "1"}
        self.target = {"schema": "fixture", "targetReference": "disposable", "targetEpoch": "b" * 64,
                       "principal": "migrator@127.0.0.1"}
        self.frozen = {"identity": self.identity, "database": {}, "target": self.target, "custodians": [],
                       "current": "1", "next": "1"}
        self.db = Mock()
        self.state = None
        self.db.retired_state.side_effect = lambda: self.state
        self.db.retire_login.side_effect = lambda: setattr(self, "state", "c" * 64)
        self.db.direct_grants.return_value = set()
        stack.enter_context(patch.object(authority, "database_client", return_value=self.db))

    def setup_close(self):
        attempt = closure_attempt(self.root, self.identity, self.target)
        self.frozen.update(formatVersion=1, previousClosure="genesis")
        self.history = [[1, "1", "fixture", "SQL", "V1__fixture.sql", 0, "migrator", "2026-12-23 00:00:00", 1, 1]]
        attempt.checkpoint = Mock(return_value=("d" * 64, self.history))
        (self.root / "password").write_bytes(b"placeholder")
        records = {"targetReference": {"custodians": []}, "checkpointVerification": {
            "transition": "none", "schemaBefore": "d" * 64, "history": self.history}}
        attempt.evidence = Mock(return_value=(records, {}))
        attempt.database = Mock(return_value=self.db)
        self.paths = (self.root / "primary", self.root / "mirror", str(uuid.uuid4()))
        header = launch.encode({"formatVersion": 1, "ledgerId": self.paths[2]})
        self.active = {**self.identity, "event": "CLAIMED", "previous": launch.sha(header)}
        self.raw = header + launch.encode(self.active)
        for path in self.paths[:2]:
            path.write_bytes(self.raw)
        (self.root / "containment" / (self.id + ".json")).write_bytes(launch.encode(self.frozen))
        self.enterContext(patch.object(launch, "ledger_paths", return_value=self.paths))
        self.enterContext(patch.object(launch, "boottime", time.monotonic))
        self.envelope = closure_evidence(attempt, self.identity, "1", "validated", "d" * 64, self.history, issued=True)
        self.review = self.envelope["details"]
        self.genesis(attempt)
        return attempt

    def genesis(self, attempt):
        (self.root / "genesis").mkdir(exist_ok=True)
        (self.root / "genesis" / (attempt.id + ".json")).write_bytes(launch.encode({
            "formatVersion": 1, "kind": "genesis", "classification": authority.QUALIFIED,
            "observedAt": self.envelope["observedAt"], "validUntil": self.envelope["validUntil"],
            "scopeSha256": attempt.digest,
            "details": {"ledgerId": self.paths[2], "targetReference": self.target["targetReference"]}}))

    def test_backup_retires_before_waiting_for_interrupted_drain_and_then_retries(self):
        path = authority.containment_path(self.id, "cleanup")
        path.touch()
        with path.open("ab") as interrupted, patch.object(launch, "boottime", side_effect=[10, 101]):
            fcntl.flock(interrupted, fcntl.LOCK_EX | fcntl.LOCK_NB)
            with self.assertRaisesRegex(launch.Refusal, "DBA_CONTAINMENT_PENDING"):
                authority.finish_lease(self.frozen)
            self.db.retire_login.assert_called_once()
            self.db.drain.assert_not_called()
            authority.require_retirement(self.identity, self.target, self.db)
        with patch.object(launch, "boottime", time.monotonic):
            authority.finish_lease(self.frozen)
        self.db.retire_login.assert_called_once()
        self.db.drain.assert_called_once()
        self.db.revoke.assert_called_once_with(1, 1, 1, retired=True)

    def test_lock_rotation_and_retirement_record_faults_cannot_close(self):
        attempt = self.setup_close()
        with patch.object(launch, "synchronize_closure") as append:
            for method in ("lock", "retire_login"):
                with self.subTest(method=method), patch.object(self.db, method, side_effect=OSError(method)):
                    with self.assertRaises(OSError):
                        authority.deny_lease(self.frozen)
                    with self.assertRaisesRegex(launch.Refusal, "DBA_CONTAINMENT_PENDING"):
                        authority.close(attempt)
            publish = authority.publish_file
            def fail_retirement(path, raw, *args):
                if ".retired-" in path.name:
                    raise OSError("retirement store interrupted")
                return publish(path, raw, *args)
            with patch.object(authority, "publish_file", side_effect=fail_retirement):
                with self.assertRaises(OSError):
                    authority.deny_lease(self.frozen)
            self.assertEqual(self.state, "c" * 64)
            with self.assertRaisesRegex(launch.Refusal, "DBA_CONTAINMENT_PENDING"):
                authority.close(attempt)
            append.assert_not_called()

    def test_retirement_scope_and_current_credential_incarnation_are_required(self):
        attempt = self.setup_close()
        authority.drain_contained(self.frozen, authority.deny_lease(self.frozen))
        with patch.object(launch, "synchronize_closure") as append:
            self.state = "e" * 64
            with self.assertRaisesRegex(launch.Refusal, "DBA_CONTAINMENT_PENDING"):
                authority.close(attempt)
            self.state = "c" * 64
            attempt.target = {**self.target, "targetEpoch": "e" * 64}
            with self.assertRaisesRegex(launch.Refusal, "AUTHORITY_MISMATCH"):
                authority.close(attempt)
            append.assert_not_called()

    def test_failed_revocation_or_reconciliation_cannot_append(self):
        attempt = self.setup_close()
        authority.deny_lease(self.frozen)
        with patch.object(launch, "synchronize_closure") as append:
            with patch.object(self.db, "revoke", side_effect=OSError("revocation")):
                with self.assertRaises(OSError):
                    authority.drain_contained(self.frozen, self.db)
            with self.assertRaisesRegex(launch.Refusal, "DBA_CONTAINMENT_PENDING"):
                authority.close(attempt)
            authority.drain_contained(self.frozen, self.db)
            self.db.direct_grants.return_value = {"residual phase grant"}
            with self.assertRaisesRegex(launch.Refusal, "INVALID_GRANTS"):
                authority.close(attempt)
            self.db.direct_grants.return_value = set()
            attempt.checkpoint.side_effect = launch.Refusal("INVALID_SCHEMA")
            with self.assertRaisesRegex(launch.Refusal, "INVALID_SCHEMA"):
                authority.close(attempt)
            append.assert_not_called()

    def test_receipt_and_issuance_history_survive_interrupted_closed_append(self):
        attempt = self.setup_close()
        authority.drain_contained(self.frozen, authority.deny_lease(self.frozen))
        with patch.object(launch, "synchronize_closure", side_effect=OSError("append interrupted")):
            with self.assertRaises(OSError):
                authority.close(attempt)
            self.assertFalse((self.root / "password").exists())
            self.assertTrue(authority.credential_issued(attempt))
            self.assertEqual(len(list((self.root / "closures").iterdir())), 1)
        original = authority.read_closure_intent(attempt.id)
        # Exercise a later wall-clock second with no frozen receipt timestamp.
        time.sleep(1.05)
        authority.close(attempt)
        self.assertEqual(original, authority.read_closure_intent(attempt.id))
        ledger, _ = launch.read_ledgers(*self.paths)
        self.assertEqual(authority.committed_closure(original, ledger)["independentReview"], self.review)


if __name__ == "__main__":
    unittest.main(verbosity=2)

"""Focused closure tests using real ledgers and filesystem faults, with modeled DB and clock inputs."""

import errno
import os
import secrets
import signal
import stat
import subprocess
import time
import unittest
from datetime import datetime, timedelta, timezone
from unittest.mock import Mock, patch
import uuid

import test_fu01 as fixtures
import test_fu02 as previous
from test_fu02 import authority, launch


class ClosureTransaction(unittest.TestCase):
    def setUp(self):
        self.fixture = previous.Containment()
        self.addCleanup(self.fixture.doCleanups)
        self.fixture.setUp()
        self.attempt = self.fixture.setup_close()
        self.fixture.db.retire_login.side_effect = lambda: setattr(self.fixture, "state", "c" * 64)
        authority.drain_contained(self.fixture.frozen, authority.deny_lease(self.fixture.frozen))
        self.paths = self.fixture.paths
        self.raw = self.fixture.raw

    def close(self):
        authority.close(self.attempt)

    def intent(self):
        return authority.read_closure_intent(self.attempt.id)

    def prior(self, issued_at=None):
        raw, state = launch.read_ledgers(*self.paths)
        following = authority.Attempt.__new__(authority.Attempt)
        following.id = str(uuid.uuid4())
        following.target = self.fixture.target
        following.record = {"previousClosure": state[3], "generation": "2",
                            "issuedAt": issued_at or fixtures.stamp(datetime.fromtimestamp(time.time() + 1, timezone.utc)),
                            "current": "1"}
        following.ledger = lambda: (self.paths, raw, state)
        return following.prior_closure(state[3])

    def sync_fault(self, path, after=None):
        actual = os.fsync
        identity = path.stat()

        def sync(fd):
            if os.path.samestat(identity, os.fstat(fd)):
                if after is None:
                    raise OSError(errno.EIO, "injected ledger fsync")
                actual(fd)
                after()
            else:
                actual(fd)
        return patch.object(os, "fsync", side_effect=sync)

    def test_equal_ledgers_after_failed_mirror_sync_are_not_authoritative(self):
        with self.sync_fault(self.paths[1]):
            with self.assertRaisesRegex(launch.Refusal, "DURABLE_EVIDENCE_FAILURE"):
                self.close()
        self.assertEqual(self.paths[0].read_bytes(), self.paths[1].read_bytes())
        self.assertFalse(self.intent().seal.exists())
        with self.assertRaisesRegex(launch.Refusal, "CLOSURE_PENDING"):
            self.prior()
        identity = self.intent().digest
        # Even a fully readable retry must sync the mirror again.
        with self.sync_fault(self.paths[1]):
            with self.assertRaisesRegex(launch.Refusal, "DURABLE_EVIDENCE_FAILURE"):
                self.close()
        self.close()
        self.assertEqual(self.intent().digest, identity)
        self.assertEqual(self.prior()["claimId"], self.fixture.claim)

    def test_prefix_after_short_write_or_flush_failure_is_recovered(self):
        for stage in ("partial-write", "flush"):
            with self.subTest(stage=stage):
                self.paths[0].write_bytes(self.raw)
                self.paths[1].write_bytes(self.raw)
                intent_path = authority.closure_intent_path(self.attempt.id)
                if intent_path.exists():
                    prior = self.intent()
                    prior.seal.unlink()
                    intent_path.unlink()
                original = launch.open_file

                class Fault:
                    def __init__(self, stream):
                        self.stream = stream

                    def __enter__(self):
                        self.stream.__enter__()
                        return self

                    def __exit__(self, *args):
                        return self.stream.__exit__(*args)

                    def write(self, raw):
                        if stage == "partial-write":
                            return self.stream.write(raw[:23])
                        return self.stream.write(raw)

                    def flush(self):
                        self.stream.flush()
                        raise OSError(errno.EIO, "flush completion unobserved")

                    def fileno(self):
                        return self.stream.fileno()

                def wrapped(path, flags=os.O_RDONLY):
                    stream = original(path, flags)
                    return Fault(stream) if path == self.paths[1] and flags & os.O_APPEND else stream

                with patch.object(launch, "open_file", side_effect=wrapped):
                    with self.assertRaisesRegex(launch.Refusal, "DURABLE_EVIDENCE_FAILURE"):
                        self.close()
                intent = self.intent()
                self.assertTrue(launch.encode(intent.event).startswith(self.paths[1].read_bytes()[len(self.raw):]))
                self.assertFalse(intent.seal.exists())
                self.close()
                self.assertEqual(self.prior()["claimId"], self.fixture.claim)

    def test_child_exit_after_primary_flush_leaves_only_exact_tail_recoverable(self):
        identity = self.paths[0].stat()
        real_sync = os.fsync

        def stop(fd):
            if os.path.samestat(identity, os.fstat(fd)):
                os._exit(63)
            real_sync(fd)

        pid = os.fork()
        if pid == 0:
            with patch.object(os, "fsync", side_effect=stop):
                self.close()
            os._exit(1)
        self.assertEqual(os.waitstatus_to_exitcode(os.waitpid(pid, 0)[1]), 63)
        self.assertEqual(self.paths[0].read_bytes(), self.raw + launch.encode(self.intent().event))
        self.assertEqual(self.paths[1].read_bytes(), self.raw)
        self.assertFalse(self.intent().seal.exists())
        self.close()
        self.assertEqual(self.paths[0].read_bytes(), self.paths[1].read_bytes())
        self.assertEqual(self.prior()["outcome"], "validated")

    def test_conflicting_tail_is_not_rewritten(self):
        with self.sync_fault(self.paths[1]):
            with self.assertRaises(launch.Refusal):
                self.close()
        foreign = self.raw + b"unrelated bytes"
        self.paths[1].write_bytes(foreign)
        with self.assertRaisesRegex(launch.Refusal, "CONSUMPTION_UNAVAILABLE"):
            self.close()
        self.assertEqual(self.paths[1].read_bytes(), foreign)
        self.assertFalse(self.intent().seal.exists())

    def test_first_ledger_open_failure_preserves_base_and_prepared_digest(self):
        original = launch.open_file

        def fail(path, flags=os.O_RDONLY):
            if path == self.paths[0] and flags & os.O_APPEND:
                raise OSError(errno.EIO, "cannot open primary")
            return original(path, flags)

        with patch.object(launch, "open_file", side_effect=fail):
            with self.assertRaisesRegex(launch.Refusal, "DURABLE_EVIDENCE_FAILURE"):
                self.close()
        saved = self.intent()
        self.assertEqual([path.read_bytes() for path in self.paths[:2]], [self.raw, self.raw])
        self.close()
        self.assertEqual(saved, self.intent())
        self.assertEqual(self.prior()["claimId"], self.fixture.claim)

    def test_missing_intent_refuses_even_when_both_ledgers_match(self):
        self.close()
        authority.closure_intent_path(self.attempt.id).unlink()
        with self.assertRaisesRegex(launch.Refusal, "CLOSURE_PENDING"):
            self.prior()

    def test_expiry_during_mirror_sync_needs_fresh_validation_and_keeps_identity(self):
        wall = [time.time()]
        valid_until = [int(wall[0]) + 10]
        path = self.fixture.root / "closure-review" / (self.attempt.id + ".json")

        def refresh():
            expiry = fixtures.stamp(datetime.fromtimestamp(valid_until[0], timezone.utc))
            path.write_bytes(launch.encode({**self.fixture.envelope, "validUntil": expiry}))

        refresh()
        with patch.object(authority.time, "time", side_effect=lambda: wall[0]), patch.object(
                authority.time, "time_ns", side_effect=lambda: int(wall[0] * authority.NANOSECONDS)), patch.object(
                launch, "boottime", return_value=0.0):
            with self.sync_fault(self.paths[1], after=lambda: wall.__setitem__(0, valid_until[0] + 1)):
                with self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                    self.close()
            intent = self.intent()
            self.assertFalse(intent.seal.exists())
            with self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                self.close()
            valid_until[0] += 30
            refresh()
            self.close()
            self.assertEqual(intent, self.intent())
            wall[0] += 1
            self.assertEqual(self.prior()["validUntil"], valid_until[0])

    def test_expiry_while_staging_proposal_prevents_confirmation(self):
        wall = [time.time()]
        expiry = int(wall[0]) + 10
        actual = os.fsync

        def stage(fd):
            path = authority.closure_intent_path(self.attempt.id)
            if path.exists() and self.paths[0].read_bytes() == self.paths[1].read_bytes() != self.raw:
                metadata = os.fstat(fd)
                if stat.S_ISREG(metadata.st_mode) and all(
                        not os.path.samestat(metadata, ledger.stat()) for ledger in self.paths[:2]):
                    wall[0] = expiry + 1
            actual(fd)

        path = self.fixture.root / "closure-review" / (self.attempt.id + ".json")
        valid_until = fixtures.stamp(datetime.fromtimestamp(expiry, timezone.utc))
        path.write_bytes(launch.encode({**self.fixture.envelope, "validUntil": valid_until}))
        with patch.object(authority.time, "time", side_effect=lambda: wall[0]), patch.object(os, "fsync", side_effect=stage):
            with self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                self.close()
        self.assertFalse(self.intent().seal.exists())

    def test_expiry_during_provisional_publication_keeps_closure_pending(self):
        expiry = int(time.time()) + 2
        valid_until = fixtures.stamp(datetime.fromtimestamp(expiry, timezone.utc))
        review = self.fixture.root / "closure-review" / (self.attempt.id + ".json")
        review.write_bytes(launch.encode({**self.fixture.envelope, "validUntil": valid_until}))
        rename = os.rename

        def delayed(source, destination):
            if destination.name.startswith(".pending-closure-"):
                os.kill(os.getpid(), signal.SIGSTOP)
            rename(source, destination)

        pid = os.fork()
        if pid == 0:
            try:
                with patch.object(os, "rename", delayed):
                    self.close()
            except launch.Refusal as failure:
                os._exit(0 if str(failure) == "EXTERNAL_EVIDENCE_UNVERIFIED" else 2)
            os._exit(1)
        _, stopped = os.waitpid(pid, os.WUNTRACED)
        self.assertTrue(os.WIFSTOPPED(stopped))
        try:
            self.assertFalse(self.intent().seal.exists())
            time.sleep(max(0.0, expiry - time.time()) + 0.05)
        finally:
            os.kill(pid, signal.SIGCONT)
            _, status = os.waitpid(pid, 0)
        self.assertEqual(os.waitstatus_to_exitcode(status), 0)
        self.assertFalse(self.intent().seal.exists())
        with self.assertRaisesRegex(launch.Refusal, "CLOSURE_PENDING"):
            self.prior()

    def test_child_exit_after_provisional_rename_requires_a_new_decision(self):
        rename = os.rename

        def stop(source, destination):
            rename(source, destination)
            if destination.name.startswith(".pending-closure-"):
                os._exit(63)

        pid = os.fork()
        if pid == 0:
            with patch.object(os, "rename", stop):
                self.close()
            os._exit(1)
        self.assertEqual(os.waitstatus_to_exitcode(os.waitpid(pid, 0)[1]), 63)
        intent = self.intent()
        self.assertFalse(intent.seal.exists())
        self.assertTrue(list(intent.seal.parent.glob(".pending-closure-*")))
        with patch.object(authority.time, "time", return_value=time.time() + 400):
            with self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                self.close()
        self.close()
        self.assertEqual(self.intent(), intent)
        self.assertEqual(self.prior()["claimId"], self.fixture.claim)

    def test_epoch_is_checked_after_provisional_publication(self):
        self.fixture.db.epoch.side_effect = [None, launch.Refusal("INVALID_TARGET")]
        with self.assertRaisesRegex(launch.Refusal, "INVALID_TARGET"):
            self.close()
        self.assertEqual(self.fixture.db.epoch.call_count, 2)
        intent = self.intent()
        self.assertFalse(intent.seal.exists())
        self.fixture.db.epoch.side_effect = None
        self.close()
        self.assertEqual(self.intent(), intent)

    def test_successor_issue_time_must_follow_confirmed_decision(self):
        wall = [int(time.time()) + 0.25]
        early = fixtures.stamp(datetime.fromtimestamp(wall[0] + 2, timezone.utc))
        rename = os.rename

        def delayed(source, destination):
            rename(source, destination)
            if destination.name.startswith(".pending-closure-"):
                wall[0] += 5

        with patch.object(authority.time, "time", side_effect=lambda: wall[0]), patch.object(
                authority.time, "time_ns", side_effect=lambda: int(wall[0] * authority.NANOSECONDS)), patch.object(
                os, "rename", delayed):
            self.close()
            seal = launch.decode(self.intent().seal.read_bytes())
            self.assertGreater(seal["confirmedAtNs"], seal["checkedBeforeNs"])
            with self.assertRaisesRegex(launch.Refusal, "CLOSURE_PENDING"):
                self.prior(early)
            self.assertEqual(self.prior()["confirmedAtNs"], seal["confirmedAtNs"])

    def test_sealed_retry_and_successor_validate_the_same_retained_review(self):
        self.close()
        path = self.intent().seal
        original = path.read_bytes()
        for invalid_detail in ({"transition": "unrelated"}, {"loginDenialSha256": None},
                               {"reconciliationSha256": "0" * 64}):
            with self.subTest(invalid_detail=invalid_detail):
                seal = launch.decode(original)
                review = seal["proposal"]["independentReview"]["details"]
                review.update(invalid_detail)
                if invalid_detail.get("loginDenialSha256", True) is None:
                    del review["loginDenialSha256"]
                path.write_bytes(launch.encode(seal))
                for read_seal in (self.close, self.prior):
                    with self.assertRaises((launch.Refusal, FileNotFoundError)):
                        read_seal()
        path.write_bytes(original)
        self.assertEqual(self.prior()["claimId"], self.fixture.claim)

    def test_a_confirmed_publication_can_be_retained_after_expiry(self):
        wall = [time.time()]
        expiry = launch.utc(self.fixture.envelope["validUntil"])
        rename = os.rename

        def delayed(source, destination):
            if launch.is_digest(destination.name):
                wall[0] = expiry + 1
            rename(source, destination)

        with patch.object(authority.time, "time", side_effect=lambda: wall[0]), patch.object(
                authority.time, "time_ns", side_effect=lambda: int(wall[0] * authority.NANOSECONDS)), patch.object(
                os, "rename", delayed):
            self.close()
            closure = self.prior()
            self.assertLess(closure["confirmedAtNs"], expiry * authority.NANOSECONDS)
            self.assertGreater(wall[0], expiry)

    def close_with_seal_rollback(self):
        wall = [int(time.time()) + 0.25]
        self.enterContext(patch.object(time, "time", side_effect=lambda: wall[0]))
        self.enterContext(patch.object(time, "time_ns", side_effect=lambda: int(wall[0] * authority.NANOSECONDS)))
        rename = os.rename

        def rollback(source, destination):
            if launch.is_digest(destination.name):
                wall[0] -= 1
            rename(source, destination)

        with patch.object(os, "rename", side_effect=rollback):
            with self.assertRaisesRegex(launch.Refusal, "CLOSURE_PENDING"):
                self.close()
        intent = self.intent()
        original = intent.seal.read_bytes()
        confirmed = launch.decode(original)["confirmedAtNs"]
        self.assertLess(time.time_ns(), confirmed)
        issued_at = fixtures.stamp(datetime.fromtimestamp(confirmed // authority.NANOSECONDS + 1, timezone.utc))
        self.assertGreater(launch.utc(issued_at) * authority.NANOSECONDS, confirmed)
        return wall, intent, original, issued_at

    def test_clock_rollback_during_seal_publication_leaves_close_pending(self):
        publication = self.fixture.root / "operation.json"
        publication.write_bytes(self.attempt.raw)
        wall, intent, original, issued_at = self.close_with_seal_rollback()
        self.assertFalse(publication.exists())
        with self.assertRaisesRegex(launch.Refusal, "CLOSURE_PENDING"):
            self.prior(issued_at)

        wall[0] = launch.utc(issued_at)
        with patch.object(authority, "independent", side_effect=AssertionError("already decided")):
            self.close()
        self.assertFalse(publication.exists())
        self.assertEqual(intent.seal.read_bytes(), original)
        self.assertEqual(self.prior(issued_at)["claimId"], self.fixture.claim)

    def test_sealed_retry_refuses_replacement_after_clock_recovery(self):
        publication = self.fixture.root / "operation.json"
        publication.write_bytes(self.attempt.raw)
        wall, intent, original, issued_at = self.close_with_seal_rollback()
        closed_ledger = self.paths[0].read_bytes()
        replacement = launch.encode({**self.attempt.record, "ownerAuthorization": "replacement"})
        publication.write_bytes(replacement)
        wall[0] = launch.utc(issued_at)
        self.assertEqual(self.prior(issued_at)["claimId"], self.fixture.claim)

        with self.assertRaisesRegex(launch.Refusal, "AUTHORITY_MISMATCH"):
            self.close()

        identity = {"attemptId": str(uuid.uuid4()), "generation": "2"}
        following = previous.closure_attempt(self.fixture.root, identity, self.fixture.target,
                                             previous_closure=intent.digest, issued_at=issued_at)
        following.record["admittedAt"] = issued_at
        following.raw = launch.encode(following.record)
        following.digest = launch.sha(following.raw)
        deadline = launch.Deadline(following.record, wall=time.time, elapsed=launch.boottime)
        with patch.object(launch, "Deadline", return_value=deadline):
            with self.assertRaisesRegex(launch.Refusal, "CLOSURE_PENDING"):
                authority.reserve(following)
        self.assertEqual(publication.read_bytes(), replacement)
        self.assertEqual(intent.seal.read_bytes(), original)
        self.assertEqual([path.read_bytes() for path in self.paths[:2]], [closed_ledger, closed_ledger])

    def test_sealed_retry_clears_exact_reservation_only_with_retained_denial(self):
        self.close()
        intent = self.intent()
        original = intent.seal.read_bytes()
        publication = self.fixture.root / "operation.json"
        publication.write_bytes(self.attempt.raw)
        denial = authority.denial_path(self.fixture.identity)
        denial_bytes = denial.read_bytes()
        denial.unlink()
        with self.assertRaises(FileNotFoundError):
            self.close()
        self.assertEqual(publication.read_bytes(), self.attempt.raw)

        authority.publish_file(denial, denial_bytes)
        self.close()
        self.assertFalse(publication.exists())
        self.assertEqual(intent.seal.read_bytes(), original)
        self.assertEqual(self.prior()["claimId"], self.fixture.claim)

    def test_replacement_publication_is_preserved_and_blocks_closure(self):
        publication = self.fixture.root / "operation.json"
        replacement = launch.encode({"formatVersion": 1, "state": "DENIED"})
        publication.write_bytes(replacement)
        with self.assertRaisesRegex(launch.Refusal, "AUTHORITY_MISMATCH"):
            self.close()
        intent = self.intent()
        self.assertEqual(publication.read_bytes(), replacement)
        self.assertEqual([path.read_bytes() for path in self.paths[:2]], [self.raw, self.raw])
        self.assertFalse(intent.seal.exists())

        publication.unlink()
        self.close()
        self.assertEqual(self.intent(), intent)
        self.assertEqual(self.prior()["claimId"], self.fixture.claim)

    def test_child_exit_after_seal_rename_can_only_recover_the_existing_decision(self):
        rename = os.rename

        def stop(source, destination):
            rename(source, destination)
            if launch.is_digest(destination.name):
                os._exit(63)

        pid = os.fork()
        if pid == 0:
            with patch.object(os, "rename", side_effect=stop):
                self.close()
            os._exit(1)
        self.assertEqual(os.waitstatus_to_exitcode(os.waitpid(pid, 0)[1]), 63)
        intent = self.intent()
        original = intent.seal.read_bytes()
        with patch.object(authority, "independent", side_effect=AssertionError("already decided")), patch.object(
                authority.time, "time", return_value=time.time() + 400):
            self.close()
            self.assertEqual(intent.seal.read_bytes(), original)
            self.assertEqual(self.prior()["claimId"], self.fixture.claim)

    def test_seal_directory_sync_failure_refuses_until_confirmation(self):
        real_sync = authority.sync_directory
        closures = self.fixture.root / "closures"

        def fail(directory):
            if directory == closures and self.intent().seal.exists():
                raise OSError(errno.EIO, "seal directory sync failed")
            real_sync(directory)

        with patch.object(authority, "sync_directory", side_effect=fail):
            with self.assertRaises(OSError):
                self.close()
            with self.assertRaises(OSError):
                self.prior()
        digest = self.intent().digest
        self.close()
        self.assertEqual(self.intent().digest, digest)
        self.assertEqual(self.prior()["claimId"], self.fixture.claim)

    def test_named_containment_restores_the_prepared_checkpoint_in_each_pending_state(self):
        self.close()
        predecessor = self.intent()
        prior_bytes = self.paths[0].read_bytes()
        root, fixture = self.fixture.root, self.fixture
        db = fixture.db
        schema = "d" * 64
        history = [*fixture.history, [2, "2", "reports", "SQL", "V2__reports.sql", 0, "migrator",
                                      "2026-12-23 00:00:01", 1, 1]]
        issue_time = fixtures.stamp(datetime.fromtimestamp(time.time() + 1, timezone.utc))

        for state in ("no-tail", "split-tail", "equal-tails"):
            with self.subTest(state=state):
                for path in self.paths[:2]:
                    path.write_bytes(prior_bytes)
                identity = {"attemptId": str(uuid.uuid4()), "claimId": str(uuid.uuid4()), "generation": "2"}
                attempt = previous.closure_attempt(root, identity, fixture.target, following="2",
                                                   previous_closure=predecessor.digest, issued_at=issue_time)
                reservation = {**identity, "event": "RESERVED", "previous": launch.sha(prior_bytes.splitlines(
                    keepends=True)[-1])}
                launch.append_event(*self.paths[:2], prior_bytes, reservation)
                launch.claim(*self.paths, attempt.record, attempt.digest, require_reservation=True)
                prefix = self.paths[0].read_bytes()
                frozen = {"formatVersion": 1, "identity": identity, "database": {}, "target": attempt.target,
                          "current": "1", "next": "2", "previousClosure": predecessor.digest, "custodians": []}
                (root / "containment" / (attempt.id + ".json")).write_bytes(launch.encode(frozen))
                (root / "password").write_bytes(b"placeholder")
                review = previous.closure_evidence(attempt, identity, "2", "applied", schema, history, issued=True)
                records = {"targetReference": {"custodians": []}, "checkpointVerification": {
                    "transition": review["details"]["transition"], "schemaBefore": schema, "history": fixture.history}}

                def evidence(*, include_fence, validity=None, ledger=None):
                    self.assertEqual(ledger[1], prefix)
                    attempt.prior_closure(predecessor.digest, validity, ledger=ledger)
                    return records, {}

                attempt.evidence = evidence
                attempt.database = Mock(return_value=db)
                attempt.checkpoint = Mock(return_value=(schema, history))
                fixture.state = None
                db.retire_login.side_effect = lambda: setattr(fixture, "state", "c" * 64)
                with patch.object(authority, "Attempt", return_value=attempt):
                    authority.contain(attempt.id, "2")

                if state == "no-tail":
                    fail = patch.object(launch, "synchronize_closure", side_effect=OSError(errno.EIO, "append"))
                else:
                    fail = self.sync_fault(self.paths[0] if state == "split-tail" else self.paths[1])
                with fail, self.assertRaises((OSError, launch.Refusal)):
                    authority.close(attempt)
                intent = authority.read_closure_intent(attempt.id)
                tails = [path.read_bytes()[len(prefix):] for path in self.paths[:2]]
                closed = launch.encode(intent.event)
                self.assertEqual(tails, {"no-tail": [b"", b""], "split-tail": [closed, b""],
                                         "equal-tails": [closed, closed]}[state])

                fixture.state = "e" * 64
                db.retire_login.side_effect = lambda: setattr(fixture, "state", "f" * 64)
                with patch.object(authority, "Attempt", return_value=attempt):
                    authority.contain(attempt.id, "2")
                progress = authority.containment_path(attempt.id, "contained-2-" + "f" * 64)
                self.assertTrue(progress.is_file())
                self.assertEqual([path.read_bytes()[len(prefix):] for path in self.paths[:2]], tails)
                authority.close(attempt)
                self.assertEqual(authority.read_closure_intent(attempt.id), intent)
                final, _ = launch.read_ledgers(*self.paths)
                self.assertEqual(authority.committed_closure(intent, final)["checkpoint"], "2")


class TimedEvidence(unittest.TestCase):
    def test_review_or_support_expiry_during_checkpoint_refuses_with_real_receipts(self):
        for expires in ("review", "support"):
            with self.subTest(expires=expires):
                self.probe(expires)

    def probe(self, expires):
        f = fixtures.SupportingReceipts()
        f.setUp()
        try:
            attempt = f.attempt
            attempt.before = attempt.after = 1
            attempt.record["target"] = "1"
            attempt.target.update({k: attempt.record[k] for k in ("targetEpoch", "targetReference")}, schema="fixture")
            f.scope["target"] = "1"
            for name in ("closure-review", "closures", "containment", "invalidated"):
                (f.root / name).mkdir()
            identity = {"attemptId": attempt.id, "claimId": str(uuid.uuid4()), "generation": attempt.record["generation"],
                        "authoritySha256": attempt.digest}
            (f.root / "invalidated" / attempt.id).write_bytes(launch.encode({
                **identity, "invalidatedAt": fixtures.stamp(f.now - timedelta(seconds=3))}))
            header = launch.encode({"formatVersion": 1, "ledgerId": str(uuid.uuid4())})
            paths = (f.root / "primary", f.root / "mirror", launch.decode(header)["ledgerId"])
            active = {**identity, "event": "CLAIMED", "previous": launch.sha(header)}
            raw = header + launch.encode(active)
            for path in paths[:2]:
                path.write_bytes(raw)
            db = Mock()
            db.direct_grants.return_value = set()
            settled = {"claimId": identity["claimId"], "checkpoint": "1", "outcome": "validated",
                       "schemaSha256": "d" * 64, "historySha256": launch.sha(launch.encode([]))}
            cp = {"schemaBefore": settled["schemaSha256"], "history": [], "transition": "none"}
            review = {**settled, "transition": "none"}
            for key, kind, producer, details in (
                ("serverQuiescenceSha256", "serverQuiescence", "independent-dba",
                 {"result": "quiescent", "sessions": 0, "activeTransactions": 0, "preparedTransactions": 0,
                  "pendingMetadataLocks": 0}),
                ("loginDenialSha256", "loginDenial", "independent-dba",
                 {"result": "denied", "principal": attempt.target["principal"], "accountLocked": True,
                  "issuedCredentialRejected": False}),
                ("reconciliationSha256", "reconciliation", "independent-reviewer",
                 {"result": "verified", "transition": "none", "beforeSchemaSha256": cp["schemaBefore"],
                  "beforeHistorySha256": settled["historySha256"], "prospectiveResult": "not-applicable"}),
            ):
                life = 1 if expires == "support" and kind == "reconciliation" else 20
                review[key] = f.make(kind, producer, {**settled, **details},
                                     validUntil=fixtures.stamp(f.now + timedelta(seconds=life)))
            (f.root / "closure-review" / (attempt.id + ".json")).write_bytes(launch.encode({
                "formatVersion": 1, "kind": "closureReview", "classification": authority.QUALIFIED,
                "scopeSha256": attempt.digest, "observedAt": fixtures.stamp(f.now - timedelta(seconds=1)),
                "validUntil": fixtures.stamp(f.now + timedelta(seconds=1 if expires == "review" else 20)),
                "details": review,
            }))
            wall = [f.now.timestamp() + 0.1]

            def checkpoint(*args):
                wall[0] += 2
                return settled["schemaSha256"], []

            attempt.checkpoint.side_effect = checkpoint
            records = {"targetReference": {"custodians": []}, "checkpointVerification": cp}
            with patch.object(launch, "ROOT", f.root), patch.object(launch, "ledger_paths", return_value=paths), patch.object(
                    authority, "containment_context", return_value=(paths, raw, active, launch.sha(launch.encode(active)),
                                                                   records, db, (f.now - timedelta(seconds=3)).timestamp())
            ), patch.object(authority.time, "time", side_effect=lambda: wall[0]), patch.object(
                    launch, "boottime", time.monotonic):
                with self.assertRaisesRegex(launch.Refusal, "EXTERNAL_EVIDENCE_UNVERIFIED"):
                    authority.close(attempt)
            attempt.checkpoint.assert_called_once()
            self.assertEqual([p.read_bytes() for p in paths[:2]], [raw, raw])
            self.assertEqual(list((f.root / "closures").iterdir()), [])
        finally:
            f.doCleanups()


class PublicationCrash(unittest.TestCase):
    def fixture(self):
        f = previous.Containment()
        self.addCleanup(f.doCleanups)
        f.setUp()
        authority.containment_path(f.id, "cleanup").touch()
        return f

    def strict(self, f):
        def protected(path, directory=False):
            info = path.lstat()
            self.assertTrue(path.is_relative_to(f.root))
            launch.require(info.st_uid == os.geteuid() and not info.st_mode & 0o022)
            launch.require(stat.S_ISDIR(info.st_mode) if directory else stat.S_ISREG(info.st_mode) and info.st_nlink == 1)
            return info
        return patch.object(launch, "protected", side_effect=protected)

    def test_backup_completes_after_actual_exit_before_and_after_marker_rename(self):
        for kind in ("denial", "retirement"):
            for stage in ("before", "after"):
                with self.subTest(kind=kind, stage=stage):
                    f = self.fixture()
                    if kind == "denial":
                        path = f.root / "invalidated" / f.id
                        body = launch.encode({**f.identity, "invalidatedAt": authority.stable_utc()})
                    else:
                        f.state = "c" * 64
                        path = authority.containment_path(f.id, "retired-" + f.state)
                        body = authority.retirement_record(f.identity, f.target, f.state)
                    rename = os.rename

                    def stop(source, destination):
                        if stage == "after":
                            rename(source, destination)
                        os._exit(63)

                    pid = os.fork()
                    if pid == 0:
                        with patch.object(os, "rename", side_effect=stop):
                            authority.publish_file(path, body)
                        os._exit(1)
                    self.assertEqual(os.waitstatus_to_exitcode(os.waitpid(pid, 0)[1]), 63)
                    self.assertEqual(path.exists(), stage == "after")
                    if path.exists():
                        self.assertEqual(path.stat().st_nlink, 1)
                    with self.strict(f), patch.object(launch, "boottime", time.monotonic):
                        authority.finish_lease(f.frozen)
                    f.db.drain.assert_called_once()
                    self.assertEqual(f.db.retire_login.call_count, 0 if kind == "retirement" and stage == "after" else 1)

    def test_old_interrupted_denial_and_retirement_cannot_suppress_backup(self):
        f = self.fixture()
        denial = f.root / "invalidated" / f.id
        retirement = authority.containment_path(f.id, "retired-" + "c" * 64)
        f.state = "c" * 64
        f.db.retire_login.side_effect = lambda: setattr(f, "state", "e" * 64)
        for path, raw in (
            (denial, launch.encode({**f.identity, "invalidatedAt": authority.stable_utc()})),
            (retirement, authority.retirement_record(f.identity, f.target, f.state)),
        ):
            alias = path.parent / ".pending-interrupted"
            alias.write_bytes(raw)
            alias.chmod(0o600)
            os.link(alias, path)
        with self.strict(f), patch.object(launch, "boottime", time.monotonic):
            authority.finish_lease(f.frozen)
            self.assertEqual(authority.require_retirement(f.identity, f.target, f.db), "e" * 64)
        self.assertEqual(denial.stat().st_nlink, 1)
        self.assertEqual(retirement.stat().st_nlink, 2)
        f.db.retire_login.assert_called_once()
        f.db.drain.assert_called_once()


def mysql_containment_probe(db, root, scripts, port):
    """Use the existing disposable fixture's ownership and connection checks."""
    from checkpoint_fixture import CUSTODIANS, ENV

    for name in ("containment", "invalidated"):
        (root / name).mkdir()
    for kind in ("denial", "retirement"):
        secret = secrets.token_urlsafe(45) + "Aa1_"
        db.issue(0, 1, secret)
        db.activate()
        configuration = root / "fu03-client.cnf"
        configuration.write_text(f"[client]\npassword={secret}\n")
        login = [db.client, f"--defaults-file={configuration}", "--no-login-paths", "--protocol=TCP",
                 "--host=127.0.0.1", f"--port={port}", "--user=i02fixture", "--ssl-mode=REQUIRED", "--execute=SELECT 1"]
        assert subprocess.run(login, env=ENV, capture_output=True, timeout=5).returncode == 0
        identifier = str(uuid.uuid4())
        identity = {"attemptId": identifier, "claimId": str(uuid.uuid4()), "generation": "1", "authoritySha256": "a" * 64}
        frozen = {"identity": identity, "database": {}, "target": db.target, "custodians": CUSTODIANS,
                  "current": "empty", "next": "1"}
        with patch.object(launch, "AUDIT", root), patch.object(launch, "boottime", time.monotonic), patch.object(
                launch, "protected", side_effect=lambda path, **_: path.lstat()), patch.object(
                authority, "database_client", return_value=db):
            authority.containment_path(identifier, "cleanup").touch()
            if kind == "denial":
                marker = root / "invalidated" / identifier
                payload = launch.encode({**identity, "invalidatedAt": authority.stable_utc()})
            else:
                db.retire_login()
                initial = db.retired_state()
                assert initial
                marker = authority.containment_path(identifier, "retired-" + initial)
                payload = authority.retirement_record(identity, db.target, initial)
            child = os.fork()
            if child == 0:
                staging = marker.parent / (".pending-" + identifier)
                staging.write_bytes(payload)
                staging.chmod(0o600)
                os.link(staging, marker)
                os._exit(63)
            assert os.waitstatus_to_exitcode(os.waitpid(child, 0)[1]) == 63 and marker.stat().st_nlink == 2
            authority.finish_lease(frozen)
            result = db.retired_state()
            assert result and db.direct_grants(locked=True) == set()
            assert db.checkpoint(0, scripts)[1] == []
            rejected = subprocess.run(login, env=ENV, timeout=5, capture_output=True)
            assert rejected.returncode != 0 and any(
                reason in rejected.stderr for reason in (b"Account is locked", b"Access denied"))
            if kind == "retirement":
                assert result != initial
            else:
                assert marker.stat().st_nlink == 1
            print(f"ACTUAL MySQL {kind} interruption: retirement, drain, exact revoke, login denial, checkpoint", flush=True)

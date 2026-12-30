"""Independently pinned verifier and DBA tools. Package as documented in the operating runbook."""

from contextlib import suppress
from dataclasses import dataclass
from datetime import datetime, timezone
import fcntl
import math
from pathlib import Path
import ipaddress
import os
import re
import secrets
import select
import signal
import stat
import sys
import tempfile
import time
import uuid
from zipfile import ZipFile

import launch as gate
from checkpoints import (restricted_runtime, CHECKPOINTS, HISTORY_DDL, VERSIONS, artifact, grants, preconditions, ranks,
                         transition_postconditions)
from database import Database, principal, runtime_grants

from launch import Refusal, encode, fields, is_digest, is_reference, is_sequence, is_uuid, read, require, sha, utc

APPROVAL = ("attemptId ownerAuthorization independentReview issuedAt expiresAt environment targetReference "
            "schema principal artifactSha256 migrationsSha256 trustSha256 current target phasePolicy recoveryPoint")
TARGET = ("environment targetReference endpoint hostname port schema principal serverUuid version distribution "
          "compileOs architecture sqlMode datadir trustSha256 checkpoint targetEpoch hostEvidence storageEvidence")
DATABASE = "admin observer socket client clientSha256 serverSha256 ingress openssl opensslSha256"
GATES = {
    "ownerAuthorization": {"decision", "approvalSha256", "recordSha256"},
    "independentReview": {"decision", "recordSha256"},
    "phasePolicy": {"current", "target", "grantsSha256"},
    "checkpointVerification": {"schemaBefore", "schemaAfter", "history", "marker", "transition"},
    "targetReference": {"databaseSha256", "hostEvidence", "storageEvidence", "tlsQualificationSha256",
                        "tlsCaPemSha256", "tlsLeafSha256", "custodians", "runtimePrincipal"},
    "admissionFence": {"decision", "fenceRecordSha256"},
    "launcherQualification": {"profileSha256", "linuxAmd64Sha256", "emergencySha256", "capacitySha256"},
    "recoveryPoint": {"archiveSha256", "restorationSha256", "checkpoint", "recoveryRecordSha256"},
}
QUALIFIED = "operational-qualified"
CLOSURE_REVIEW = {"claimId", "checkpoint", "outcome", "serverQuiescenceSha256", "reconciliationSha256",
                  "transition", "loginDenialSha256", "historySha256", "schemaSha256"}
NANOSECONDS = 10**9
RUNTIME_FILES = ("f04-c3-runtime-grants.sql", "sec02b-audit-runtime-grant.sql", "sec02c-staff-runtime-grants.sql",
                 "sec02d-notice-runtime-grants.sql", "sec02e-notification-runtime-grants.sql")


def verify_runtime(db, rank, target_evidence):
    if rank < 19:
        return
    name = target_evidence["runtimePrincipal"]
    require(name not in {db.admin, db.migrator} and name not in target_evidence["custodians"], "INVALID_GRANTS")
    with ZipFile(sys.argv[0]) as bundle:
        references = [bundle.read(path).decode("utf-8") for path in RUNTIME_FILES[:rank - 17]]
    require(db.direct_grants(locked=True, name=name) == checkpoint_runtime(references, db.schema, name, rank),
            "INVALID_GRANTS")


def checkpoint_runtime(references, schema, name, rank):
    expected = runtime_grants(references, schema, name)
    # The existing, deployed membership grants are part of the locked starting inventory.
    if rank >= 22:
        expected.update({(f"`{schema}`.`auth_staff_approval`", "INSERT", "account_id"),
                         (f"`{schema}`.`auth_staff_approval`", "DELETE", None)})
    if rank == 27:
        expected.update(restricted_runtime(schema))
    return expected


def token(value):
    require(isinstance(value, str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,119}", value),
            "EXTERNAL_EVIDENCE_UNVERIFIED")
    return value


def sync_directory(directory):
    descriptor = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        os.fsync(descriptor)
    finally:
        os.close(descriptor)


def publish_file(path, raw, mode=0o600, *, before_rename=None):
    """Durable create-once publication. An uncertain write requires reconciliation."""
    gate.protected(path.parent, directory=True)
    descriptor, temporary = tempfile.mkstemp(dir=path.parent, prefix=".pending-")
    try:
        with os.fdopen(descriptor, "wb") as stream:
            os.fchmod(stream.fileno(), mode)
            stream.write(raw)
            stream.flush()
            os.fsync(stream.fileno())
        directory = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            # All publishers serialize the create-once name check and rename. A crash
            # can leave an unused temporary file, never a second link to the record.
            fcntl.flock(directory, fcntl.LOCK_EX)
            if os.path.lexists(path):
                raise FileExistsError(path)
            if before_rename is not None:
                before_rename()
            os.rename(temporary, path)
        finally:
            os.close(directory)
        sync_directory(path.parent)
    finally:
        with suppress(FileNotFoundError):
            os.unlink(temporary)


def independent_window(record, scope, kind, detail_keys, max_seconds, now):
    require(type(record) is dict and set(record) == {
        "formatVersion", "kind", "classification", "scopeSha256", "observedAt", "validUntil", "details"
    } and type(record["formatVersion"]) is int and record["formatVersion"] == 1
            and record["kind"] == kind and record["classification"] == QUALIFIED
            and record["scopeSha256"] == scope and type(record["details"]) is dict
            and isinstance(record["observedAt"], str) and isinstance(record["validUntil"], str)
            and set(record["details"]) == detail_keys, "EXTERNAL_EVIDENCE_UNVERIFIED")
    observed, expiry = utc(record["observedAt"]), utc(record["validUntil"])
    require(observed <= now < expiry and 0 < expiry - observed <= max_seconds, "EXTERNAL_EVIDENCE_UNVERIFIED")
    details = record["details"]
    require(all(is_digest(value) for key, value in details.items() if key.endswith("Sha256")
                or key in {"schemaBefore", "schemaAfter"}), "EXTERNAL_EVIDENCE_UNVERIFIED")
    return observed, expiry


def independent(path, scope, kind, detail_keys, max_seconds=86400, *, validity=None, envelope=False):
    record = gate.decode(read(path, 65536))
    _, expiry = independent_window(record, scope, kind, detail_keys, max_seconds, time.time())
    if validity is not None:
        validity.append(expiry)
    return record if envelope else record["details"]


def evidence_scope(record, authority_digest):
    return {**{key: record[key] for key in ("attemptId", "generation", "targetReference", "targetEpoch",
                                          "current", "target", "approvalSha256", "artifactSha256",
                                          "migrationsSha256", "recoveryPoint", "previousClosure")},
            "authoritySha256": authority_digest}


def supporting(attempt, digest, kind, producer, expected, checks=None, *, validity=None, max_age=86400):
    supporting_receipt(evidence_scope(attempt.record, attempt.digest), digest, kind, producer, expected, checks,
                       validity=validity, max_age=max_age)


def supporting_receipt(scope, digest, kind, producer, expected, checks=None, *, validity=None,
                       max_age=86400, observation_window=None, at=None):
    require(is_digest(digest), "EXTERNAL_EVIDENCE_UNVERIFIED")
    raw = read(gate.AUDIT / "evidence" / kind / digest, 65536)
    require(sha(raw) == digest, "EXTERNAL_EVIDENCE_UNVERIFIED")
    receipt = gate.decode(raw)
    checks = checks or {}
    require(type(receipt) is dict and set(receipt) == {
        "formatVersion", "kind", "classification", "producer", "scope", "observedAt", "validUntil", "details"
    } and type(receipt["formatVersion"]) is int and receipt["formatVersion"] == 1
            and receipt["kind"] == kind and receipt["classification"] == QUALIFIED
            and receipt["producer"] == producer and receipt["scope"] == scope, "EXTERNAL_EVIDENCE_UNVERIFIED")
    observed, expiry = utc(receipt["observedAt"]), utc(receipt["validUntil"])
    now = time.time() if at is None else at
    require(observed <= now < expiry and 0 < expiry - observed <= max_age,
            "EXTERNAL_EVIDENCE_UNVERIFIED")
    if observation_window is not None:
        require(observation_window[0] < observed < observation_window[1], "EXTERNAL_EVIDENCE_UNVERIFIED")
    details = receipt["details"]
    require(type(details) is dict and set(details) == set(expected) | set(checks)
            and all(type(details[key]) is type(value) and details[key] == value for key, value in expected.items())
            and all(check(details[key]) for key, check in checks.items()), "EXTERNAL_EVIDENCE_UNVERIFIED")
    if validity is not None:
        validity.append(expiry)


def admission_support(attempt, records, validity):
    r = attempt.record
    checkpoint, recovery = records["checkpointVerification"], records["recoveryPoint"]
    captured = {"archiveSha256": recovery["archiveSha256"], "checkpoint": r["current"],
                "schemaSha256": checkpoint["schemaBefore"], "historySha256": sha(encode(checkpoint["history"]))}
    enrolled = records["targetReference"]
    supporting(attempt, records["ownerAuthorization"]["recordSha256"], "ownerDecision", "owner",
               {"decision": "approved", "approvalSha256": r["approvalSha256"]}, validity=validity)
    supporting(attempt, records["independentReview"]["recordSha256"], "sourceReview", "independent-reviewer",
               {"decision": "accepted", "grantsSha256": records["phasePolicy"]["grantsSha256"]}, validity=validity)
    supporting(attempt, recovery["restorationSha256"], "restoration", "independent-recovery-reviewer",
               {**captured, "result": "verified", "isolated": True},
               {"restoredTargetReference": lambda value: is_reference(value) and value != r["targetReference"],
                "restoredTargetEpoch": lambda value: is_digest(value) and value != r["targetEpoch"]},
               validity=validity)
    supporting(attempt, recovery["recoveryRecordSha256"], "recovery", "recovery-custodian",
               {**captured, "restorationSha256": recovery["restorationSha256"], "result": "usable",
                "encrypted": True}, validity=validity)
    supporting(attempt, enrolled["tlsQualificationSha256"], "tlsQualification", "independent-reviewer",
               {"result": "passed", "hostname": attempt.target["hostname"], "endpoint": attempt.target["endpoint"],
                "port": attempt.target["port"], "serverUuid": attempt.target["serverUuid"],
                "principal": attempt.target["principal"],
                "tlsCaPemSha256": enrolled["tlsCaPemSha256"], "trustSha256": r["trustSha256"],
                "correctPeerAccepted": True, "wrongCaRejected": True, "wrongHostnameRejected": True,
                "wrongTargetRejected": True, "leafSha256": enrolled["tlsLeafSha256"]}, validity=validity)
    for kind, field in (("linuxAmd64", "linuxAmd64Sha256"), ("emergency", "emergencySha256"),
                        ("capacity", "capacitySha256")):
        supporting(attempt, records["launcherQualification"][field], kind, "independent-reviewer",
                   {"result": "passed", "profileSha256": r["launcherSha256"]}, validity=validity)
    if "admissionFence" in records:
        supporting(attempt, records["admissionFence"]["fenceRecordSha256"], "writerFence", "independent-dba",
                   {"result": "fenced", "custodians": enrolled["custodians"],
                    "grantsSha256": records["phasePolicy"]["grantsSha256"]}, validity=validity, max_age=120)


def closure_support(scope, account_name, envelope, denied_at, before_schema, before_history, issued, *,
                    validity=None, at=None):
    review = envelope["details"]
    settled = {key: review[key] for key in ("claimId", "checkpoint", "outcome", "schemaSha256", "historySha256")}
    window = denied_at, utc(envelope["observedAt"])
    for key, kind, producer, details in (
        ("serverQuiescenceSha256", "serverQuiescence", "independent-dba",
         {"result": "quiescent", "sessions": 0, "activeTransactions": 0, "preparedTransactions": 0,
          "pendingMetadataLocks": 0}),
        ("loginDenialSha256", "loginDenial", "independent-dba",
         {"result": "denied", "principal": account_name, "accountLocked": True,
          "issuedCredentialRejected": issued}),
        ("reconciliationSha256", "reconciliation", "independent-reviewer",
         {"result": "verified", "transition": review["transition"], "beforeSchemaSha256": before_schema,
          "beforeHistorySha256": sha(encode(before_history)),
          "prospectiveResult": "verified" if review["transition"] != "none" else "not-applicable"}),
    ):
        supporting_receipt(scope, review[key], kind, producer, {**settled, **details}, max_age=300,
                           observation_window=window, validity=validity, at=at)


def stable_utc():
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def phase_grants_digest(attempt):
    return sha(encode(sorted(grants(attempt.target["schema"], attempt.before, attempt.after),
                             key=lambda item: (item[0], item[1], item[2] or ""))))


def validate_enrollment(approval, target, record):
    require(all(approval[key] == record[key] for key in APPROVAL.split() if key in record)
            and all(target[key] == approval[key] for key in
                    ("environment", "targetReference", "schema", "principal", "trustSha256"))
            and target["checkpoint"] == record["current"] and target["targetEpoch"] == record["targetEpoch"]
            and is_digest(record["targetEpoch"]) and is_uuid(target["serverUuid"]),
            "AUTHORITY_MISMATCH")
    user, host = principal(target["principal"])
    dns_name = r"(?=.*[a-z])(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
    try:
        port = int(target["port"])
        endpoint = ipaddress.IPv4Address(target["endpoint"])
    except ValueError:
        raise Refusal("INVALID_TARGET") from None
    if host != "localhost" and not re.fullmatch(dns_name, host):
        try:
            require(str(ipaddress.IPv4Address(host)) == host, "INVALID_TARGET")
        except ValueError:
            raise Refusal("INVALID_TARGET") from None
    require(user.lower() != "root" and str(endpoint) == target["endpoint"]
            and 0 < port <= 65535 and str(port) == target["port"]
            and len(target["hostname"]) <= 253 and re.fullmatch(dns_name, target["hostname"])
            and target["datadir"].endswith("/") and "//" not in target["datadir"]
            and re.fullmatch(r"/[a-zA-Z0-9_./-]+/", target["datadir"])
            and not {".", ".."} & set(target["datadir"].split("/")[1:-1])
            and re.fullmatch(r"[A-Z0-9_]+(?:,[A-Z0-9_]+)*", target["sqlMode"])
            and [target[key] for key in ("version", "distribution", "compileOs", "architecture")] ==
            ["8.4.13", "MySQL Community Server - GPL", "Linux", "x86_64"], "INVALID_TARGET")
    require(all(is_reference(target[key]) for key in ("environment", "hostEvidence", "storageEvidence")),
            "INVALID_TARGET")


class Attempt:
    def __init__(self, attempt_id, reservation_bytes=None):
        require(is_uuid(attempt_id), "INVALID_ADMISSION")
        self.id = attempt_id
        self.directory = gate.ROOT / "attempts" / attempt_id
        self.raw = read(self.directory / "reservation.json")
        require(reservation_bytes is None or reservation_bytes == self.raw, "AUTHORITY_MISMATCH")
        self.record = gate.reservation(self.raw)
        self.digest = sha(self.raw)
        require(self.record["attemptId"] == attempt_id, "AUTHORITY_MISMATCH")
        approval = read(self.directory / "approval.json")
        self.enrollment_raw = read(self.directory / "target.json")
        require(sha(approval) == self.record["approvalSha256"]
                and sha(self.enrollment_raw) == self.record["enrollmentSha256"],
                "AUTHORITY_MISMATCH")
        self.approval, self.target = fields(approval, APPROVAL), fields(self.enrollment_raw, TARGET)
        validate_enrollment(self.approval, self.target, self.record)
        self.before, self.after = ranks(self.record["current"], self.record["target"])
        jar = self.directory / "release.jar"
        require(gate.file_digest(jar) == self.record["artifactSha256"]
                and sha(read(self.directory / "trust.p12", 65536)) == self.record["trustSha256"]
                and read(self.directory / "hosts") == f"{self.target['endpoint']} {self.target['hostname']}\n".encode()
                and sha(read(self.directory / "hosts")) == self.record["hostsSha256"], "ARTIFACT_OR_TRUST_MISMATCH")
        self.scripts = artifact(jar)

    def ledger(self):
        paths = gate.ledger_paths()
        return paths, *gate.read_ledgers(*paths)

    def active(self, state=None, *, containment=False, ledger=None):
        paths, raw, (_, active, _, previous_closure, previous) = self.ledger() if ledger is None else ledger
        require(active is not None and active["attemptId"] == self.id and active["authoritySha256"] == self.digest
                and active["generation"] == self.record["generation"]
                and (state is None or active["event"] == state), "CLOSURE_PENDING")
        require(previous_closure == self.record["previousClosure"], "CLOSURE_PENDING")
        if not containment:
            self.prior_closure(previous_closure, ledger=ledger)
        return paths, raw, active, previous

    def prior_closure(self, last, validity=None, *, ledger=None):
        require(last == self.record["previousClosure"], "CLOSURE_PENDING")
        if last == "genesis":
            evidence = independent(gate.AUDIT / "genesis" / f"{self.id}.json", self.digest,
                                   "genesis", {"ledgerId", "targetReference"}, validity=validity)
            require(evidence == {"ledgerId": gate.ledger_paths()[2], "targetReference": self.target["targetReference"]},
                    "CLOSURE_PENDING")
            return None
        require(is_digest(last), "CLOSURE_PENDING")
        paths, raw, _ = self.ledger() if ledger is None else ledger
        events = [gate.decode(line) for line in raw.splitlines()[1:]]
        closed = next((event for event in reversed(events) if event["event"] == "CLOSED"), None)
        require(closed is not None and closed["closureSha256"] == last, "CLOSURE_PENDING")
        intent = read_closure_intent(closed["attemptId"])
        require(intent.event == closed, "CLOSURE_PENDING")
        closure = committed_closure(intent, raw)
        require(closure["attemptId"] != self.id
                and int(closure["generation"]) < int(self.record["generation"])
                and closure["confirmedAtNs"] <= int(utc(self.record["issuedAt"])) * NANOSECONDS
                and closure["targetReference"] == self.target["targetReference"]
                and closure["checkpoint"] == self.record["current"]
                and closure["ledgerId"] == paths[2], "CLOSURE_PENDING")
        return closure

    def evidence(self, include_fence, validity=None, *, ledger=None):
        records = {
            name: self.gate_record(name, validity) for name in GATES if include_fence or name != "admissionFence"
        }
        require(records["ownerAuthorization"]["decision"] == "approved"
                and records["ownerAuthorization"]["approvalSha256"] == self.record["approvalSha256"]
                and records["independentReview"]["decision"] == "accepted"
                and records["phasePolicy"] == {"current": self.record["current"], "target": self.record["target"],
                                               "grantsSha256": phase_grants_digest(self)}
                and records["launcherQualification"]["profileSha256"] == self.record["launcherSha256"]
                and records["recoveryPoint"]["checkpoint"] == self.record["current"], "EXTERNAL_EVIDENCE_UNVERIFIED")
        checkpoint = records["checkpointVerification"]
        transition = CHECKPOINTS[self.after - 1].prospective if self.after != self.before else ""
        require(type(checkpoint["history"]) is list and checkpoint["transition"] == (transition or "none")
                and (checkpoint["marker"] is None or isinstance(checkpoint["marker"], str)),
                "EXTERNAL_EVIDENCE_UNVERIFIED")
        database = self.database_configuration(records["targetReference"])
        prior = self.prior_closure(self.record["previousClosure"], validity, ledger=ledger)
        if prior is not None:
            require(prior["history"] == checkpoint["history"] and prior["schemaSha256"] == checkpoint["schemaBefore"],
                    "CLOSURE_PENDING")
        if include_fence:
            require(records["admissionFence"]["decision"] == "fenced", "WRITER_FENCE_UNPROVED")
        admission_support(self, records, validity)
        return records, database

    def gate_record(self, name, validity=None):
        path = gate.AUDIT / "gates" / name / (token(self.record[name]) + ".json")
        return independent(path, self.digest, name, GATES[name], 120 if name == "admissionFence" else 86400,
                           validity=validity)

    def database_configuration(self, target):
        database = read(self.directory / "database.json")
        require(sha(database) == target["databaseSha256"] and target["hostEvidence"] == self.target["hostEvidence"]
                and target["storageEvidence"] == self.target["storageEvidence"]
                and sha(read(self.directory / "tls-ca.pem", 65536)) == target["tlsCaPemSha256"], "INVALID_TARGET")
        return fields(database, DATABASE)

    def database(self, configuration, deadline=None, *, observer=False):
        return database_client(configuration, self.target, self.id, deadline, observer=observer)

    def checkpoint(self, db, policy, rank):
        digest, history = db.checkpoint(rank, self.scripts)
        expected_digest = policy["schemaAfter"] if rank != self.before else policy["schemaBefore"]
        require(digest == expected_digest, "INVALID_SCHEMA")
        if rank == self.before:
            require(history == policy["history"], "INVALID_HISTORY")
        else:
            require(history[:-1] == policy["history"] and history[-1][6] == principal(self.target["principal"])[0],
                    "INVALID_HISTORY")
            db.data_checks(transition_postconditions(rank))
        if rank >= 12:
            marker = db.rows("SELECT JSON_ARRAY(CAST(enforcement_at AS CHAR)) FROM auth_identity_cutover WHERE id=1")
            require(marker == [[policy["marker"]]], "INVALID_CHECKPOINT_DATA")
        return digest, history


def verify(raw):
    record = gate.reservation(raw)
    attempt = Attempt(record["attemptId"], raw)
    gate.assert_not_invalidated(attempt.id)
    gate.assert_credential_lease(attempt.id, attempt.digest)
    attempt.active("RESERVED")
    operation_deadline = gate.Deadline(record)
    expiry = []
    records, configuration = attempt.evidence(include_fence=True, validity=expiry)
    deadline = CredentialDeadline(operation_deadline, min(expiry))
    db = attempt.database(configuration, deadline, observer=True)
    db.fence(records["targetReference"]["custodians"], migration_login=True)
    require(db.direct_grants(locked=False) == grants(attempt.target["schema"], attempt.before, attempt.after),
            "INVALID_GRANTS")
    attempt.checkpoint(db, records["checkpointVerification"], attempt.before)
    verify_runtime(db, attempt.before, records["targetReference"])
    if attempt.after != attempt.before:
        db.data_checks(preconditions(attempt.after))
    db.migration_tls(read(attempt.directory / "password"), attempt.directory / "tls-client.cnf",
                     attempt.directory / "tls-ca.pem", records["targetReference"]["tlsLeafSha256"],
                     configuration["openssl"], configuration["opensslSha256"])
    db.fence(records["targetReference"]["custodians"], migration_login=True)
    gate.assert_not_invalidated(attempt.id)
    gate.assert_credential_lease(attempt.id, attempt.digest)
    deadline.remaining()
    return encode({"formatVersion": 1, "authoritySha256": attempt.digest, "verified": sorted(gate.EVIDENCE)})


def database_client(configuration, target, attempt_id, deadline=None, *, observer=False):
    end = gate.boottime() + 90

    def remaining():
        duration = end - gate.boottime()
        require(duration > 0, "DATABASE_OBSERVATION_UNAVAILABLE")
        if deadline is not None:
            gate.assert_not_invalidated(attempt_id)
            return min(duration, deadline.remaining())
        return duration

    remaining()
    return Database(configuration, target, gate.ROOT / "work", remaining, observer=observer)


def reserve(attempt):
    deadline = gate.Deadline(attempt.record)
    gate.assert_not_invalidated(attempt.id)
    paths, raw, (seen, active, generation, closure, previous) = attempt.ledger()
    require(attempt.id not in seen and active is None and not os.path.lexists(gate.ROOT / "operation.json"),
            "CLOSURE_PENDING")
    require(int(attempt.record["generation"]) > generation, "AUTHORITY_MISMATCH")
    attempt.prior_closure(closure)
    records, configuration = attempt.evidence(include_fence=False)
    db = attempt.database(configuration, deadline)
    db.fence(records["targetReference"]["custodians"], migration_login=False)
    require(db.direct_grants(locked=True) == grants(attempt.target["schema"], attempt.before), "INVALID_GRANTS")
    deadline.remaining()
    event = {"event": "RESERVED", "previous": previous, "attemptId": attempt.id,
             "generation": attempt.record["generation"], "authoritySha256": attempt.digest,
             "claimId": str(uuid.uuid4())}
    claim = {**event, "event": "CLAIMED", "previous": sha(encode(event))}
    gate.require_closure_capacity(raw, claim, reservation=event)
    frozen = {"formatVersion": 1, "identity": event_identity(event), "database": configuration,
              "target": attempt.target, "current": attempt.record["current"], "next": attempt.record["target"],
              "previousClosure": closure, "custodians": records["targetReference"]["custodians"]}
    publish_file(gate.AUDIT / "containment" / (attempt.id + ".json"), encode(frozen))
    gate.append_event(*paths[:2], raw, event)


def open_database(attempt):
    attempt.active("RESERVED")
    gate.assert_not_invalidated(attempt.id)
    require(not os.path.lexists(gate.ROOT / "operation.json"), "CLOSURE_PENDING")
    deadline = gate.Deadline(attempt.record)
    records, configuration = attempt.evidence(include_fence=False)
    db = attempt.database(configuration, deadline)
    db.fence(records["targetReference"]["custodians"], migration_login=False)
    require(db.direct_grants(locked=True) == grants(attempt.target["schema"], attempt.before), "INVALID_GRANTS")
    return db, records


def bootstrap(attempt):
    require(attempt.before == 0, "INVALID_CHECKPOINT")
    db, records = open_database(attempt)
    require(db.empty_schema(), "INVALID_SCHEMA")
    gate.assert_not_invalidated(attempt.id)
    db.raw(HISTORY_DDL)
    attempt.checkpoint(db, records["checkpointVerification"], 0)


def issue(attempt):
    db, records = open_database(attempt)
    attempt.checkpoint(db, records["checkpointVerification"], attempt.before)
    verify_runtime(db, attempt.before, records["targetReference"])
    if attempt.after != attempt.before:
        db.data_checks(preconditions(attempt.after))
    secret = secrets.token_urlsafe(45) + "Aa1_"
    publish_file(attempt.directory / "password", secret.encode("ascii"))
    publish_file(attempt.directory / "tls-client.cnf", f"[client]\npassword={secret}\n".encode("ascii"))
    publish_file(containment_path(attempt.id, "issued"), encode(event_identity(attempt.active("RESERVED")[2])))
    gate.assert_not_invalidated(attempt.id)
    db.issue(attempt.before, attempt.after, secret)
    db.fence(records["targetReference"]["custodians"], migration_login=False)


def event_identity(active):
    return {key: active[key] for key in ("attemptId", "generation", "authoritySha256", "claimId")}


def containment_path(attempt_id, suffix):
    require(is_uuid(attempt_id), "INVALID_ADMISSION")
    return gate.AUDIT / "containment" / f"{attempt_id}.{suffix}"


def credential_issued(attempt):
    return (os.path.lexists(containment_path(attempt.id, "issued"))
            or os.path.lexists(attempt.directory / "password")
            or os.path.lexists(gate.credential_lease_path(attempt.id)))


def retirement_record(identity, target, state):
    return encode({"formatVersion": 1, "identity": identity, "targetEpoch": target["targetEpoch"],
                   "principal": target["principal"], "credentialStateSha256": state})


def require_retirement(identity, target, db):
    state = db.retired_state()
    require(is_digest(state), "DBA_CONTAINMENT_PENDING")
    path = containment_path(identity["attemptId"], "retired-" + state)
    require(os.path.lexists(path), "DBA_CONTAINMENT_PENDING")
    require(read(path) == retirement_record(identity, target, state), "AUTHORITY_MISMATCH")
    sync_directory(path.parent)
    return state


def retired_record_complete(identity, target, state):
    if not is_digest(state):
        return False
    path = containment_path(identity["attemptId"], "retired-" + state)
    if not os.path.lexists(path) or path.lstat().st_nlink != 1:
        return False
    return read(path) == retirement_record(identity, target, state)


def containment_progress(identity, target, checkpoint, db, *, retain=False):
    state = require_retirement(identity, target, db)
    path = containment_path(identity["attemptId"], f"contained-{checkpoint}-{state}")
    evidence = encode({"formatVersion": 1, "identity": identity, "targetEpoch": target["targetEpoch"],
                       "principal": target["principal"], "checkpoint": checkpoint, "credentialStateSha256": state})
    if retain:
        try:
            publish_file(path, evidence)
        except FileExistsError:
            pass
    require(os.path.lexists(path), "DBA_CONTAINMENT_PENDING")
    require(read(path) == evidence, "AUTHORITY_MISMATCH")
    sync_directory(path.parent)


def frozen_containment(attempt_id, *, ledger=None):
    require(is_uuid(attempt_id), "INVALID_ADMISSION")
    if ledger is None:
        _, ledger = closure_ledger(attempt_id)
    _, _, state = ledger
    _, active, _, prior, _ = state
    require(active is not None and active["attemptId"] == attempt_id, "CLOSURE_PENDING")
    frozen = gate.decode(read(gate.AUDIT / "containment" / (attempt_id + ".json")))
    require(frozen["formatVersion"] == 1 and frozen["identity"] == event_identity(active)
            and frozen["previousClosure"] == prior, "AUTHORITY_MISMATCH")
    return frozen


class CredentialDeadline:
    def __init__(self, operation, expiry):
        self.operation = operation
        self.expiry = expiry
        self.elapsed_end = gate.boottime() + expiry - time.time()

    def remaining(self):
        duration = min(self.operation.remaining(), self.expiry - time.time(), self.elapsed_end - gate.boottime())
        require(duration > 0, "DEADLINE_EXPIRED")
        return duration


def deny_lease(frozen):
    identity = frozen["identity"]
    # The held lease excludes CLOSED and any next issuance, even on a partial ledger append.
    try:
        retain_denial(identity)
    finally:
        db = database_client(frozen["database"], frozen["target"], identity["attemptId"])
        db.lock()
        state = db.retired_state()
        if not retired_record_complete(identity, frozen["target"], state):
            db.retire_login()
            state = db.retired_state()
            require(is_digest(state), "DBA_CONTAINMENT_PENDING")
            path = containment_path(identity["attemptId"], "retired-" + state)
            try:
                publish_file(path, retirement_record(identity, frozen["target"], state))
            except FileExistsError:
                # The other lease process may have completed the same retirement.
                pass
        require_retirement(identity, frozen["target"], db)
    return db


def finish_lease(frozen):
    attempt_id = frozen["identity"]["attemptId"]
    # Initial retirement must succeed independently of an interrupted drain owner.
    db = deny_lease(frozen)
    path = containment_path(attempt_id, "cleanup")
    metadata = gate.protected(path)
    with gate.open_file(path, os.O_WRONLY) as lock:
        require(os.path.samestat(os.fstat(lock.fileno()), metadata), "AUTHORITY_MISMATCH")
        end = gate.boottime() + 90
        while True:
            try:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                break
            except BlockingIOError:
                require(gate.boottime() < end, "DBA_CONTAINMENT_PENDING")
                time.sleep(gate.SUPERVISION_TICK)
        drain_contained(frozen, db)


def watch_lease(frozen, deadline, parent_pipe):
    attempt_id = frozen["identity"]["attemptId"]
    finished = False
    try:
        while True:
            gate.assert_not_invalidated(attempt_id)
            remaining = deadline.remaining()
            if select.select([parent_pipe], [], [], min(gate.SUPERVISION_TICK, remaining))[0]:
                finished = os.read(parent_pipe, 1) == b"D"
                break
    except Refusal:
        pass
    finally:
        if not finished:
            finish_lease(frozen)


def activate_and_publish(attempt, frozen, deadline, watcher_alive):
    with gate.launch_lock():
        attempt.active("RESERVED")
        require(not os.path.lexists(gate.ROOT / "operation.json"), "CLOSURE_PENDING")
        password = attempt.directory / "password"
        require(gate.protected(password).st_mode & 0o777 == 0o600 and len(read(password)) == 64, "INVALID_ADMISSION")
        db = attempt.database(frozen["database"], deadline)
        db.fence(frozen["custodians"], migration_login=False)
        require(db.direct_grants(locked=True) == grants(db.schema, attempt.before, attempt.after), "INVALID_GRANTS")
        watcher_alive()
        db.activate()
        gate.approved_launch(attempt.record, attempt.directory, attempt.raw, deadline)
        gate.assert_not_invalidated(attempt.id)
        deadline.remaining()
        watcher_alive()
        publish_file(gate.ROOT / "operation.json", attempt.raw, 0o644)
        print("RELEASE AUTHORITY PUBLISHED", file=sys.stderr, flush=True)
    while True:
        watcher_alive()
        gate.assert_not_invalidated(attempt.id)
        remaining = deadline.remaining()
        try:
            with gate.launch_lock():
                _, (_, active, _, _, _) = gate.read_ledgers(*gate.ledger_paths())
                require(active and event_identity(active) == frozen["identity"], "AUTHORITY_MISMATCH")
                if active["event"] == "CLAIMED":
                    # A claimed attempt whose launcher released the lock cannot be resumed.
                    return
        except Refusal as failure:
            if str(failure) != "CLOSURE_PENDING":
                raise
        time.sleep(min(gate.SUPERVISION_TICK, remaining))


def publish(attempt):
    """Foreground DBA lease with an independent child to retire credentials if the parent disappears."""
    with gate.launch_lock():
        attempt.active("RESERVED")
        gate.assert_not_invalidated(attempt.id)
        expiry = [utc(attempt.record["expiresAt"])]
        attempt.evidence(include_fence=True, validity=expiry)
        deadline = CredentialDeadline(gate.Deadline(attempt.record), min(expiry))
        frozen = frozen_containment(attempt.id)
        lease_path = gate.credential_lease_path(attempt.id)
        publish_file(lease_path, encode({"authoritySha256": attempt.digest, "wallExpiryNs": int(deadline.expiry * 1e9),
                                        "elapsedExpiryNs": int(deadline.elapsed_end * 1e9), "publisherPid": os.getpid(),
                                        "publisherStart": gate.publisher_start(os.getpid())}))
        publish_file(gate.AUDIT / "containment" / (attempt.id + ".cleanup"), b"")
        lease = gate.open_file(lease_path, os.O_WRONLY)
        fcntl.flock(lease, fcntl.LOCK_EX | fcntl.LOCK_NB)
    with lease:
        reader, writer = os.pipe()
        ready_reader, ready_writer = os.pipe()
        try:
            child = os.fork()
        except BaseException:
            for fd in (reader, writer, ready_reader, ready_writer):
                os.close(fd)
            raise
        if child == 0:
            os.close(writer)
            os.close(ready_reader)
            try:
                os.setsid()
                os.write(ready_writer, b"R")
                os.close(ready_writer)
                watch_lease(frozen, deadline, reader)
            except BaseException:
                os.write(2, b"RELEASE AUTHORITY DBA_CONTAINMENT_PENDING\n")
                os._exit(1)
            os._exit(0)
        os.close(reader)
        os.close(ready_writer)
        signals = {}

        def stop(_signum, _frame):
            raise Refusal("CREDENTIAL_LEASE_INTERRUPTED")

        def watcher_alive():
            require(os.waitid(os.P_PID, child, os.WEXITED | os.WNOHANG | os.WNOWAIT) is None,
                    "CREDENTIAL_LEASE_UNAVAILABLE")

        try:
            for value in (signal.SIGTERM, signal.SIGHUP):
                signals[value] = signal.signal(value, stop)
            readable, _, _ = select.select([ready_reader], [], [], deadline.remaining())
            require(readable and os.read(ready_reader, 1) == b"R", "CREDENTIAL_LEASE_UNAVAILABLE")
            activate_and_publish(attempt, frozen, deadline, watcher_alive)
        finally:
            try:
                finish_lease(frozen)
                with suppress(BrokenPipeError):
                    os.write(writer, b"D")
            finally:
                os.close(ready_reader)
                os.close(writer)
                os.waitpid(child, 0)
                for value, handler in signals.items():
                    signal.signal(value, handler)


def invalidate(attempt_id):
    require(is_uuid(attempt_id), "INVALID_ADMISSION")
    _, (_, active, _, _, _) = gate.read_ledgers(*gate.ledger_paths())
    require(active is not None and active["attemptId"] == attempt_id, "CLOSURE_PENDING")
    retain_denial(event_identity(active))


def retain_denial(identity):
    path = denial_path(identity)
    try:
        publish_file(path, encode({**identity, "invalidatedAt": stable_utc()}))
    except FileExistsError:
        recover_denial(path, identity)


def recover_denial(path, identity):
    """Repair only the old publisher's exact two-link crash state in a protected directory."""
    parent = gate.protected(path.parent, directory=True)
    metadata = path.lstat()
    if metadata.st_nlink != 1:
        descriptor = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            fcntl.flock(descriptor, fcntl.LOCK_EX)
            metadata = path.lstat()
            if metadata.st_nlink != 1:
                require(stat.S_ISREG(metadata.st_mode) and metadata.st_uid == parent.st_uid
                        and stat.S_IMODE(metadata.st_mode) == 0o600 and metadata.st_nlink == 2,
                        "AUTHORITY_MISMATCH")
                with gate.open_file(path) as stream:
                    require(os.path.samestat(metadata, os.fstat(stream.fileno())), "AUTHORITY_MISMATCH")
                    raw = stream.read(8193)
                    require(len(raw) <= 8192, "AUTHORITY_MISMATCH")
                    denial_timestamp(raw, identity)
                    aliases = []
                    for candidate in path.parent.glob(".pending-*"):
                        with suppress(FileNotFoundError):
                            if os.path.samestat(metadata, candidate.lstat()):
                                aliases.append(candidate)
                    require(len(aliases) == 1, "AUTHORITY_MISMATCH")
                    aliases[0].unlink()
        finally:
            os.close(descriptor)
    metadata = gate.protected(path)
    with gate.open_file(path) as stream:
        require(os.path.samestat(metadata, os.fstat(stream.fileno())), "AUTHORITY_MISMATCH")
        raw = stream.read(8193)
        require(len(raw) <= 8192, "AUTHORITY_MISMATCH")
        denied_at = denial_timestamp(raw, identity)
        os.fsync(stream.fileno())
    sync_directory(path.parent)
    return denied_at


def denial_path(identity):
    return gate.AUDIT / "invalidated" / identity["attemptId"]


def read_denial(identity):
    return denial_timestamp(read(denial_path(identity)), identity)


def denial_timestamp(raw, identity):
    marker = gate.decode(raw)
    require(type(marker) is dict and set(marker) == {*identity, "invalidatedAt"}, "AUTHORITY_MISMATCH")
    denied_at = utc(marker.pop("invalidatedAt"))
    require(marker == identity and 0 < denied_at <= time.time(), "AUTHORITY_MISMATCH")
    return denied_at


def containment_context(attempt, validity, *, ledger=None):
    require(not gate.credential_lease_live(attempt.id), "CLOSURE_PENDING")
    paths, raw, active, previous = attempt.active(ledger=ledger)
    identity = event_identity(active)
    denied_at = recover_denial(denial_path(identity), identity)
    records, configuration = attempt.evidence(include_fence=False, validity=validity, ledger=ledger)
    db = attempt.database(configuration)
    return paths, raw, active, previous, records, db, denied_at


def contain(attempt_id, checkpoint):
    require(not gate.credential_lease_live(attempt_id), "CLOSURE_PENDING")
    intent, ledger = closure_ledger(attempt_id)
    frozen = frozen_containment(attempt_id, ledger=ledger)
    db = drain_contained(frozen, deny_lease(frozen))
    if checkpoint == "uncertain":
        return
    attempt = Attempt(attempt_id)
    attempt.active(ledger=ledger)
    require(checkpoint in {attempt.record["current"], attempt.record["target"]}
            and (intent is None or checkpoint == intent.receipt["checkpoint"]), "INVALID_CHECKPOINT")
    records, _ = attempt.evidence(include_fence=False, ledger=ledger)
    settled = VERSIONS.index(checkpoint)
    attempt.checkpoint(db, records["checkpointVerification"], settled)
    db.revoke(attempt.before, attempt.after, settled, retired=True)
    db.fence(records["targetReference"]["custodians"], migration_login=False)
    containment_progress(frozen["identity"], frozen["target"], checkpoint, db, retain=True)


def drain_contained(frozen, db):
    attempt_id = frozen["identity"]["attemptId"]
    # A missing session record never authorizes killing a connection.
    session_path = gate.AUDIT / "sessions" / (attempt_id + ".json")
    expected = []
    if os.path.lexists(session_path):
        review = independent(session_path, frozen["identity"]["authoritySha256"], "sessions",
                             {"claimId", "connectionIds"}, 300)
        expected = review["connectionIds"]
        require(review["claimId"] == frozen["identity"]["claimId"] and type(expected) is list
                and all(type(value) is int and value > 0 for value in expected), "UNEXPECTED_SESSION")
    db.drain(expected)
    db.fence(frozen["custodians"], migration_login=False)
    before, after = ranks(frozen["current"], frozen["next"])
    db.revoke(before, after, before, retired=True)
    db.fence(frozen["custodians"], migration_login=False)
    containment_progress(frozen["identity"], frozen["target"], frozen["current"], db, retain=True)
    return db


@dataclass(frozen=True)
class ClosureIntent:
    receipt: dict
    digest: str

    @property
    def event(self):
        return gate.closed_event(self.receipt, self.receipt["previous"], self.digest)

    @property
    def seal(self):
        return gate.AUDIT / "closures" / self.digest

    def base(self, raw):
        size = self.receipt["ledgerBaseSize"]
        require(0 < size <= len(raw) and sha(raw[:size]) == self.receipt["ledgerBaseSha256"],
                "CONSUMPTION_UNAVAILABLE")
        return raw[:size]

    def recovery_ledger(self, paths):
        require(paths[2] == self.receipt["ledgerId"], "CONSUMPTION_UNAVAILABLE")
        prefix = None
        for path in paths[:2]:
            raw = read(path, gate.MAX_LEDGER)
            base = self.base(raw)
            require((prefix is None or prefix == base) and encode(self.event).startswith(raw[len(base):]),
                    "CONSUMPTION_UNAVAILABLE")
            prefix = base
        return paths, prefix, self.base_state(prefix)

    def base_state(self, prefix):
        state = gate.ledger_state(prefix, self.receipt["ledgerId"])
        active, previous = state[1], state[4]
        require(active is not None and event_identity(active) == event_identity(self.receipt)
                and previous == self.receipt["previous"], "CONSUMPTION_UNAVAILABLE")
        return state


def closure_intent_path(attempt_id):
    require(is_uuid(attempt_id), "CLOSURE_PENDING")
    return gate.AUDIT / "closures" / (attempt_id + ".intent")


def read_closure_intent(attempt_id):
    path = closure_intent_path(attempt_id)
    require(os.path.lexists(path), "CLOSURE_PENDING")
    raw = read(path, 65536)
    receipt = gate.decode(raw)
    require(type(receipt) is dict and set(receipt) == {
        "formatVersion", "attemptId", "claimId", "generation", "authoritySha256", "ledgerId", "targetReference",
        "targetEpoch", "checkpoint", "outcome", "schemaSha256", "history", "historySha256", "recoveryPoint",
        "ledgerBaseSize", "ledgerBaseSha256", "previous"
    } and type(receipt["formatVersion"]) is int and receipt["formatVersion"] == 2
            and receipt["attemptId"] == attempt_id and type(receipt["ledgerBaseSize"]) is int
            and 0 < receipt["ledgerBaseSize"] <= gate.MAX_LEDGER
            and is_uuid(receipt["ledgerId"]) and is_uuid(receipt["claimId"]) and is_sequence(receipt["generation"])
            and is_reference(receipt["targetReference"]) and is_reference(receipt["recoveryPoint"])
            and all(is_digest(receipt[key]) for key in ("ledgerBaseSha256", "previous", "authoritySha256",
                                                       "targetEpoch", "historySha256", "schemaSha256"))
            and receipt["checkpoint"] in VERSIONS and receipt["outcome"] in ("unchanged", "applied", "validated")
            and type(receipt["history"]) is list and receipt["historySha256"] == sha(encode(receipt["history"]))
            and raw == encode(receipt), "CLOSURE_PENDING")
    return ClosureIntent(receipt, sha(raw))


def closure_ledger(attempt_id):
    path = closure_intent_path(attempt_id)
    intent = read_closure_intent(attempt_id) if os.path.lexists(path) else None
    paths = gate.ledger_paths()
    if intent is not None and not os.path.lexists(intent.seal):
        return intent, intent.recovery_ledger(paths)
    return intent, (paths, *gate.read_ledgers(*paths))


def closure_rank(record, active, review):
    before, after = ranks(record["current"], record["target"])
    require(review["claimId"] == active["claimId"] and review["checkpoint"] in (
        record["current"], record["target"]), "CLOSURE_PENDING")
    rank = VERSIONS.index(review["checkpoint"])
    outcome = review["outcome"]
    admissible = {"unchanged"} if rank == before else {"applied"}
    if before == after:
        admissible.add("validated")
    transition = (CHECKPOINTS[after - 1].prospective or "none") if rank != before else "none"
    require(isinstance(outcome, str) and outcome in admissible
            and (outcome == "unchanged" or active["event"] == "CLAIMED")
            and review["transition"] == transition, "CLOSURE_PENDING")
    return rank


def validate_seal(intent, base, seal):
    receipt = intent.receipt
    _, active, _, previous_closure, _ = intent.base_state(base)
    require(type(seal) is dict and set(seal) == {"formatVersion", "proposal", "checkedBeforeNs", "confirmedAtNs"}
            and type(seal["formatVersion"]) is int and seal["formatVersion"] == 2
            and type(seal["checkedBeforeNs"]) is int and type(seal["confirmedAtNs"]) is int,
            "CLOSURE_PENDING")
    proposal = seal["proposal"]
    require(type(proposal) is dict and set(proposal) == {"intentSha256", "reservation", "enrollment",
            "independentReview", "invalidatedAt", "validUntil", "beforeSchemaSha256"}
            and proposal["intentSha256"] == intent.digest and type(proposal["validUntil"]) is int
            and type(proposal["invalidatedAt"]) is int and is_digest(proposal["beforeSchemaSha256"])
            and isinstance(proposal["reservation"], str) and isinstance(proposal["enrollment"], str),
            "CLOSURE_PENDING")
    started, confirmed = seal["checkedBeforeNs"], seal["confirmedAtNs"]
    require(0 < started <= confirmed < proposal["validUntil"] * NANOSECONDS, "CLOSURE_PENDING")

    reservation_raw = proposal["reservation"].encode("utf-8")
    enrollment_raw = proposal["enrollment"].encode("utf-8")
    require(sha(reservation_raw) == receipt["authoritySha256"], "CLOSURE_PENDING")
    record = gate.reservation(reservation_raw, historical_seal=True)
    require(all(record[key] == receipt[key] for key in ("attemptId", "generation", "targetReference",
                                                       "targetEpoch", "recoveryPoint"))
            and record["previousClosure"] == previous_closure
            and sha(enrollment_raw) == record["enrollmentSha256"], "CLOSURE_PENDING")
    target = fields(enrollment_raw, TARGET)
    require(target["targetReference"] == record["targetReference"] and target["targetEpoch"] == record["targetEpoch"]
            and target["checkpoint"] == record["current"], "CLOSURE_PENDING")
    principal(target["principal"])

    envelope = proposal["independentReview"]
    _, review_expiry = independent_window(envelope, receipt["authoritySha256"], "closureReview", CLOSURE_REVIEW,
                                          300, started / NANOSECONDS)
    review = envelope["details"]
    rank = closure_rank(record, active, review)
    history = receipt["history"]
    applied = receipt["outcome"] == "applied"
    require(all(review[key] == receipt[key] for key in ("claimId", "checkpoint", "outcome", "schemaSha256",
                                                       "historySha256"))
            and len(history) == rank and all(type(row) is list and len(row) == 10 for row in history)
            and (applied or proposal["beforeSchemaSha256"] == receipt["schemaSha256"]), "CLOSURE_PENDING")
    identity = event_identity(active)
    denied_at = read_denial(identity)
    require(denied_at == proposal["invalidatedAt"], "CLOSURE_PENDING")
    issuance = containment_path(identity["attemptId"], "issued")
    issued = os.path.lexists(issuance)
    if issued:
        require(read(issuance) == encode(identity), "AUTHORITY_MISMATCH")
    validity = [review_expiry]
    closure_support(evidence_scope(record, receipt["authoritySha256"]), target["principal"], envelope, denied_at,
                    proposal["beforeSchemaSha256"], history[:-1] if applied else history, issued,
                    at=confirmed / NANOSECONDS, validity=validity)
    require(proposal["validUntil"] <= min(validity), "CLOSURE_PENDING")
    return {**receipt, "confirmedAtNs": confirmed, "validUntil": proposal["validUntil"], "independentReview": review}


def committed_closure(intent, raw):
    require(os.path.lexists(intent.seal), "CLOSURE_PENDING")
    base = intent.base(raw)
    require(raw[len(base):].startswith(encode(intent.event)), "CLOSURE_PENDING")
    gate.protected(intent.seal)
    with gate.open_file(intent.seal) as stream:
        seal_raw = stream.read(65537)
        require(len(seal_raw) <= 65536, "CLOSURE_PENDING")
        seal = gate.decode(seal_raw)
        require(seal_raw == encode(seal), "CLOSURE_PENDING")
        closure = validate_seal(intent, base, seal)
        os.fsync(stream.fileno())
    sync_directory(intent.seal.parent)
    require(closure["confirmedAtNs"] <= time.time_ns(), "CLOSURE_PENDING")
    return closure


class ClosureFreshness:
    def __init__(self):
        self.elapsed = gate.boottime()
        self.wall = time.time()
        self.latest_wall = self.wall
        self.latest_elapsed = self.elapsed
        self.validity = []

    def check(self):
        wall, elapsed = time.time(), gate.boottime()
        require(math.isfinite(wall) and math.isfinite(elapsed) and math.isfinite(self.wall)
                and wall >= self.latest_wall - 0.25 and elapsed >= self.latest_elapsed, "INVALID_TIME")
        self.latest_wall = max(wall, self.latest_wall)
        self.latest_elapsed = elapsed
        now = max(self.latest_wall, self.wall + elapsed - self.elapsed)
        require(self.validity and now < min(self.validity), "EXTERNAL_EVIDENCE_UNVERIFIED")
        return now


def publish_closure(intent, proposal, db, freshness):
    # The provisional publication has no admission authority. Check both sides of
    # its durable write so a pause inside publication cannot qualify stale evidence.
    provisional = intent.seal.with_name(".pending-closure-" + uuid.uuid4().hex)
    payload = encode(proposal)
    started = None

    def check_boundary():
        db.epoch()
        return math.ceil(freshness.check() * NANOSECONDS)

    def before_publication():
        nonlocal started
        started = check_boundary()

    try:
        publish_file(provisional, payload, before_rename=before_publication)
        require(read(provisional, 65536) == payload, "DURABLE_EVIDENCE_FAILURE")
        confirmed = check_boundary()
        require(0 < started <= confirmed < proposal["validUntil"] * NANOSECONDS, "EXTERNAL_EVIDENCE_UNVERIFIED")
        seal = {"formatVersion": 2, "proposal": proposal, "checkedBeforeNs": started, "confirmedAtNs": confirmed}
        # This seal attests to the completed, timely event. Its own persistence
        # can finish later. Without a named seal the next close starts fresh.
        publish_file(intent.seal, encode(seal))
    finally:
        with suppress(FileNotFoundError):
            provisional.unlink()


def clear_publication(attempt):
    authority = gate.ROOT / "operation.json"
    if os.path.lexists(authority):
        require(read(authority) == attempt.raw, "AUTHORITY_MISMATCH")
        authority.unlink()
    sync_directory(authority.parent)


def close(attempt):
    freshness = ClosureFreshness()
    intent_path = closure_intent_path(attempt.id)
    intent, ledger = closure_ledger(attempt.id)
    if intent is not None:
        require(intent.receipt["authoritySha256"] == attempt.digest, "CLOSURE_PENDING")
        if os.path.lexists(intent.seal):
            closure = committed_closure(intent, ledger[1])
            clear_publication(attempt)
            require(closure["confirmedAtNs"] <= time.time_ns(), "CLOSURE_PENDING")
            return
    paths, raw, active, previous, records, db, denied_at = containment_context(attempt, freshness.validity, ledger=ledger)
    envelope = independent(gate.AUDIT / "closure-review" / (attempt.id + ".json"), attempt.digest,
                           "closureReview", CLOSURE_REVIEW, 300, validity=freshness.validity, envelope=True)
    review = envelope["details"]
    rank = closure_rank(attempt.record, active, review)
    checkpoint = records["checkpointVerification"]
    identity = event_identity(active)
    issued = credential_issued(attempt)
    if issued:
        containment_progress(identity, attempt.target, review["checkpoint"], db)
        issuance = containment_path(attempt.id, "issued")
        if os.path.lexists(issuance):
            require(read(issuance) == encode(identity), "AUTHORITY_MISMATCH")
            sync_directory(issuance.parent)
        else:
            # Preserve issuance history across a fault after secret-file removal.
            publish_file(issuance, encode(identity))
    closure_support(evidence_scope(attempt.record, attempt.digest), attempt.target["principal"], envelope, denied_at,
                    checkpoint["schemaBefore"], checkpoint["history"], issued, validity=freshness.validity)
    freshness.check()
    db.fence(records["targetReference"]["custodians"], migration_login=False)
    require(db.direct_grants(locked=True) == grants(attempt.target["schema"], rank), "INVALID_GRANTS")
    schema, history = attempt.checkpoint(db, checkpoint, rank)
    require(review["schemaSha256"] == schema and review["historySha256"] == sha(encode(history)), "CLOSURE_PENDING")
    verify_runtime(db, rank, records["targetReference"])
    db.fence(records["targetReference"]["custodians"], migration_login=False)
    if issued:
        containment_progress(identity, attempt.target, review["checkpoint"], db)
    require(not os.path.lexists(gate.ROOT / "supervisor.sock"), "CLOSURE_PENDING")
    freshness.check()
    receipt = {"formatVersion": 2, "attemptId": attempt.id, "claimId": active["claimId"],
               "generation": attempt.record["generation"], "authoritySha256": attempt.digest, "ledgerId": paths[2],
               "targetReference": attempt.target["targetReference"], "targetEpoch": attempt.target["targetEpoch"],
               "checkpoint": review["checkpoint"], "outcome": review["outcome"],
               "schemaSha256": schema, "history": history, "historySha256": sha(encode(history)),
               "recoveryPoint": attempt.record["recoveryPoint"], "ledgerBaseSize": len(raw),
               "ledgerBaseSha256": sha(raw), "previous": previous}
    if intent is None:
        encoded = encode(receipt)
        publish_file(intent_path, encoded)
        intent = ClosureIntent(receipt, sha(encoded))
    else:
        require(intent.receipt == receipt, "CLOSURE_PENDING")
        # A prior process may have died just after naming the intent.
        with gate.open_file(intent_path) as stream:
            os.fsync(stream.fileno())
        sync_directory(intent_path.parent)
    freshness.check()
    clear_publication(attempt)
    for name in ("password", "tls-client.cnf"):
        path = attempt.directory / name
        if os.path.lexists(path):
            gate.protected(path)
            path.unlink()
    sync_directory(attempt.directory)
    gate.synchronize_closure(*paths[:2], raw, intent.event, freshness.check)
    proposal = {"intentSha256": intent.digest, "reservation": attempt.raw.decode("utf-8"),
                "enrollment": attempt.enrollment_raw.decode("utf-8"), "independentReview": envelope,
                "invalidatedAt": int(denied_at), "validUntil": int(min(freshness.validity)),
                "beforeSchemaSha256": checkpoint["schemaBefore"]}
    publish_closure(intent, proposal, db, freshness)
    sealed_ledger, _ = gate.read_ledgers(*paths)
    committed_closure(intent, sealed_ledger)


def observe(attempt, checkpoint):
    require(checkpoint in {attempt.record["current"], attempt.record["target"]}, "INVALID_CHECKPOINT")
    configuration = attempt.database_configuration(attempt.gate_record("targetReference"))
    db = attempt.database(configuration, observer=True)
    rank = VERSIONS.index(checkpoint)
    schema, history = db.checkpoint(rank, attempt.scripts)
    sys.stdout.buffer.write(encode({"authoritySha256": attempt.digest, "targetEpoch": attempt.target["targetEpoch"],
                                    "checkpoint": checkpoint, "schemaSha256": schema, "history": history,
                                    "historySha256": sha(encode(history)),
                                    "phaseGrantsSha256": phase_grants_digest(attempt)}))


def main():
    gate.require_host()
    args = sys.argv[1:]
    if not args:
        raw = sys.stdin.buffer.read(8193)
        require(0 < len(raw) <= 8192, "EXTERNAL_EVIDENCE_UNVERIFIED")
        sys.stdout.buffer.write(verify(raw))
        return
    require(len(args) in {2, 3}, "INVALID_ADMISSION")
    action, attempt_id = args[:2]
    if action == "invalidate" and len(args) == 2:
        invalidate(attempt_id)
        return
    if action == "publish" and len(args) == 2:
        publish(Attempt(attempt_id))
        return
    operations = {"reserve": reserve, "bootstrap": bootstrap, "issue": issue, "close": close}
    with gate.launch_lock():
        if action == "contain" and len(args) == 3:
            contain(attempt_id, args[2])
        elif action == "observe" and len(args) == 3:
            observe(Attempt(attempt_id), args[2])
        else:
            require(action in operations and len(args) == 2, "INVALID_ADMISSION")
            operations[action](Attempt(attempt_id))


def cli():
    try:
        main()
    except Refusal as failure:
        print("RELEASE AUTHORITY " + str(failure), file=sys.stderr)
        sys.exit(1)
    except Exception:
        print("RELEASE AUTHORITY EVIDENCE_UNAVAILABLE", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    cli()

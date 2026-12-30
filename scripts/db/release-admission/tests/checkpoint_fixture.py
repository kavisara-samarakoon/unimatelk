"""Run each checkpoint using real MySQL and pinned Flyway on a task-owned synthetic database."""
import os
from concurrent.futures import ThreadPoolExecutor
from hashlib import file_digest
import json
from pathlib import Path
import secrets
import socket
import subprocess
import sys
import tempfile
import time
import uuid
from zipfile import ZipFile
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))

import checkpoints as policies
import database
import launch
import operations as authority
from database import Database, grant_sql, runtime_grants
from launch import Refusal, encode, sha

ENV = {"LANG": "C", "LC_ALL": "C", "TZ": "UTC"}
SCHEMA = "i02checkpoint"
MIGRATOR = "i02fixture@127.0.0.1"
RUNTIME = "i02runtime@127.0.0.1"
CUSTODIANS = ["root@localhost", "i02observer@localhost", "i02metadata@localhost"]


def factory_fixture(database_fixture, root, mysql_bin, daemon, target):
    attempt = authority.Attempt.__new__(authority.Attempt)
    attempt.id = "00000000-0000-4000-8000-000000000001"
    attempt.target = target

    def binary_digest(path):
        with path.open("rb") as stream:
            return file_digest(stream, "sha256").hexdigest()

    configuration = {"admin": "root@localhost", "observer": "i02observer@localhost",
                     "socket": str(database_fixture.socket), "ingress": "127.0.0.1",
                     "client": str(database_fixture.client), "clientSha256": binary_digest(database_fixture.client),
                     "serverSha256": binary_digest(mysql_bin / "mysqld")}
    actual = database.bounded_command
    readlink = os.readlink

    def platform_response(argv, cwd, query, cap, remaining, **kwargs):
        raw = actual(argv, cwd, query, cap, remaining, **kwargs)
        if b"@@version_compile_machine" in query:
            identity, facts = raw.splitlines()
            decoded = json.loads(facts)
            assert decoded[3] == target["serverUuid"] and Path(decoded[9]) == root / "data"
            # Normalize only the enrolled package/platform facts that differ on the disposable host.
            decoded[6:9] = ["MySQL Community Server - GPL", "Linux", "x86_64"]
            decoded[13] = 0
            return identity + b"\n" + encode(decoded)
        return raw

    def proc_link(path, *args, **kwargs):
        if Path(path) == Path("/proc") / str(daemon.pid) / "exe":
            return str(mysql_bin / "mysqld")
        return readlink(path, *args, **kwargs)

    def fixture_epoch(path, directory, pid):
        database_fixture.epoch()
        assert (path, directory, pid) == (database_fixture.socket, root / "data", daemon.pid)
        return target["targetEpoch"]

    with patch.object(launch, "ROOT", root), patch.object(launch, "boottime", time.monotonic), patch.object(
            database, "file_digest", binary_digest), patch.object(database.os, "readlink", proc_link), patch.object(
            database, "connect_epoch", side_effect=lambda path, data: (daemon.pid, fixture_epoch(path, data, daemon.pid))
    ), patch.object(database, "mysql_process", fixture_epoch), patch.object(database, "bounded_command", platform_response):
        for observer in (False, True):
            client = attempt.database(configuration, observer=observer)
            client.fence(CUSTODIANS, migration_login=False)
            assert client.checkpoint(0, database_fixture.scripts)[1] == []
            print("ACTUAL production factory and MySQL observations with fixture platform facts, observer =", observer,
                  flush=True)


def tls_material(openssl, root):
    ca, ca_key = root / "fixture-ca.pem", root / "fixture-ca.key"
    def command(*args):
        return subprocess.run([openssl, *args], check=True, cwd=root, env=ENV, timeout=10,
                              stdout=subprocess.PIPE, stderr=subprocess.DEVNULL).stdout
    command("req", "-new", "-newkey", "rsa:2048", "-x509", "-days", "1", "-nodes",
            "-subj", "/CN=Fixture CA", "-keyout", ca_key, "-out", ca)
    extensions = root / "fixture-leaf.ext"
    extensions.write_text("subjectAltName=IP:127.0.0.1\nextendedKeyUsage=serverAuth\n")
    fingerprints = []
    for name in ("server", "replacement"):
        leaf, key, csr = (root / f"{name}.{suffix}" for suffix in ("pem", "key", "csr"))
        command("req", "-new", "-newkey", "rsa:2048", "-nodes", "-subj", "/CN=127.0.0.1",
                "-keyout", key, "-out", csr)
        command("x509", "-req", "-days", "1", "-in", csr, "-CA", ca, "-CAkey", ca_key,
                "-CAcreateserial", "-extfile", extensions, "-out", leaf)
        fingerprints.append(sha(command("x509", "-in", leaf, "-outform", "DER")))
    assert len(set(fingerprints)) == 2
    return ca, fingerprints


def run_fixture(jar, mysql_bin, jdk, openssl, *, containment_only=False):
    scripts = policies.artifact(jar)
    with tempfile.TemporaryDirectory(prefix="unimatelk-i02-db-", dir="/private/tmp") as temp:
        root = Path(temp)
        ca, leaf_fingerprints = tls_material(openssl, root)
        for name in ("data", "export"):
            (root / name).mkdir(mode=0o700)
        if not containment_only:
            (root / "migrations").mkdir(mode=0o700)
            (root / "libraries").mkdir(mode=0o700)
            with ZipFile(jar) as archive:
                for entry in archive.namelist():
                    if entry.startswith("BOOT-INF/lib/") and entry.endswith(".jar"):
                        (root / "libraries" / Path(entry).name).write_bytes(archive.read(entry))
            for policy, sql in zip(policies.CHECKPOINTS, scripts):
                (root / "migrations" / policy.script).write_bytes(sql)
            classpath = str(root / "libraries" / "*")
            subprocess.run([jdk / "javac", "-cp", classpath, "-d", root, Path(__file__).with_name("CheckpointFixture.java")],
                           check=True, cwd=root, env=ENV, timeout=30)
        with socket.socket() as port_probe:
            port_probe.bind(("127.0.0.1", 0))
            port = port_probe.getsockname()[1]
        assert port > 1024 and port != 3306
        sock, pid_file = root / "mysql.sock", root / "mysqld.pid"
        args = [mysql_bin / "mysqld", "--no-defaults", "--basedir=" + str(mysql_bin.parent),
                "--datadir=" + str(root / "data"), "--socket=" + str(sock), "--pid-file=" + str(pid_file),
                "--binlog-format=ROW", "--log-bin-trust-function-creators=OFF", "--log-bin=" + str(root / "binlog"),
                "--bind-address=127.0.0.1", f"--port={port}", "--mysqlx=OFF", "--skip-name-resolve",
                "--persisted-globals-load=OFF", "--secure-file-priv=" + str(root / "export"),
                "--event-scheduler=OFF", "--require-secure-transport=ON", "--default-time-zone=+00:00",
                "--ssl-ca=" + str(ca), "--ssl-cert=" + str(root / "server.pem"),
                "--ssl-key=" + str(root / "server.key"),
                "--log-error=" + str(root / "mysql.log"),
                "--server-id=18102", "--innodb-buffer-pool-size=64M"]
        subprocess.run([*args, "--initialize-insecure"], check=True, cwd=root, env=ENV, timeout=70,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        daemon = subprocess.Popen(args, cwd=root, env=ENV, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            ready = time.monotonic() + 15
            while not (sock.is_socket() and pid_file.is_file()):
                assert daemon.poll() is None and time.monotonic() < ready, "Private MySQL startup failed"
                time.sleep(0.1)
            assert int(pid_file.read_text()) == daemon.pid and daemon.poll() is None

            class FixtureDatabase(Database):
                def epoch(self):
                    # The operational epoch and read-only observer credentials have a Linux-only contract.
                    assert daemon.poll() is None and sock.is_socket()
                    assert int(pid_file.read_text()) == daemon.pid

            db = FixtureDatabase.__new__(FixtureDatabase)
            db.schema, db.migrator, db.admin = SCHEMA, MIGRATOR, "root@localhost"
            db.dba = db.admin
            db.client, db.socket, db.work, db.ingress = mysql_bin / "mysql", sock, root, "127.0.0.1"
            db.remaining = lambda: 5
            [[version, architecture, datadir, observed_port, server_uuid, log_bin, binlog, trust]] = db.rows(
                "SELECT JSON_ARRAY(@@version,@@version_compile_machine,@@datadir,@@port,@@server_uuid,"
                "@@log_bin,@@binlog_format,@@log_bin_trust_function_creators)", schema=False)
            assert version == "8.4.13" and architecture in {"arm64", "aarch64", "x86_64"}
            assert (Path(datadir), observed_port, log_bin, binlog, trust) == (root / "data", port, 1, "ROW", 0)
            assert f"server-uuid={server_uuid}" in (root / "data/auto.cnf").read_text().splitlines()
            [[sql_mode]] = db.rows("SELECT JSON_ARRAY(@@sql_mode)", schema=False)
            db.target = {"sqlMode": sql_mode, "targetEpoch": "a" * 64, "principal": MIGRATOR}
            print("ACTUAL fixture", version, architecture, server_uuid, port, root, "PID", daemon.pid, flush=True)
            db.raw(f"CREATE DATABASE {SCHEMA} CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;"
                   "CREATE USER 'i02fixture'@'127.0.0.1' REQUIRE SSL ACCOUNT LOCK;"
                   "CREATE USER 'i02runtime'@'127.0.0.1' REQUIRE SSL ACCOUNT LOCK;"
                   "CREATE USER 'i02observer'@'localhost';"
                   "CREATE USER 'i02metadata'@'localhost';"
                   f"GRANT SELECT, TRIGGER, EVENT ON {SCHEMA}.* TO 'root'@'localhost';"
                   "GRANT SHOW_ROUTINE ON *.* TO 'root'@'localhost';"
                   f"GRANT SELECT, TRIGGER, EVENT ON {SCHEMA}.* TO 'i02metadata'@'localhost';"
                   "GRANT SHOW_ROUTINE ON *.* TO 'i02metadata'@'localhost';"
                   "GRANT LOCK TABLES ON mysql.* TO 'i02metadata'@'localhost';"
                   "GRANT PROCESS, XA_RECOVER_ADMIN ON *.* TO 'i02observer'@'localhost';"
                   f"GRANT SELECT ON {SCHEMA}.* TO 'i02observer'@'localhost';"
                   "GRANT SELECT ON performance_schema.* TO 'i02observer'@'localhost'", schema=False)
            for table in ("user", "db", "tables_priv", "columns_priv", "procs_priv", "global_grants",
                          "role_edges", "default_roles", "proxies_priv"):
                db.raw(f"GRANT SELECT ON mysql.`{table}` TO 'i02metadata'@'localhost'", schema=False)
            db.raw(policies.HISTORY_DDL)
            observer = FixtureDatabase.__new__(FixtureDatabase)
            observer.__dict__.update(db.__dict__, admin="i02observer@localhost", dba="i02metadata@localhost")
            observer.fence(CUSTODIANS, migration_login=False)
            if containment_only:
                from test_fu03 import mysql_containment_probe

                mysql_containment_probe(db, root, scripts, port)
                return
            with ThreadPoolExecutor(max_workers=1) as executor:
                guarded = executor.submit(observer._metadata_inventory, "SELECT JSON_ARRAY(SLEEP(2))")
                ready = time.monotonic() + 5
                while not db.rows("SELECT JSON_ARRAY(ID) FROM information_schema.PROCESSLIST "
                                  "WHERE USER='i02metadata' AND INFO='SELECT JSON_ARRAY(SLEEP(2))'", schema=False):
                    assert not guarded.done() and time.monotonic() < ready
                    time.sleep(0.025)
                db.raw(f"REVOKE EVENT ON {SCHEMA}.* FROM 'i02metadata'@'localhost'", schema=False)
                assert guarded.result(timeout=5) == [[0]]
            try:
                observer.empty_schema()
            except Refusal as refusal:
                assert str(refusal) == "INCOMPLETE_VISIBILITY"
            else:
                raise AssertionError("Revoked metadata scope was accepted")
            db.raw(f"GRANT EVENT ON {SCHEMA}.* TO 'i02metadata'@'localhost'", schema=False)
            print("ACTUAL scoped metadata session held grant writes until its qualified read completed", flush=True)
            db.raw("CREATE TRIGGER hidden_fixture_trigger BEFORE INSERT ON flyway_schema_history FOR EACH ROW "
                   "SET NEW.execution_time=NEW.execution_time")
            assert observer.rows("SELECT JSON_ARRAY(COUNT(*)) FROM information_schema.TRIGGERS "
                                 "WHERE TRIGGER_SCHEMA=DATABASE()") == [[0]]
            try:
                observer.checkpoint(0, scripts)
            except Refusal as refusal:
                assert str(refusal) == "INVALID_SCHEMA"
            else:
                raise AssertionError("The observer's invisible trigger was accepted")
            observer.dba = observer.admin
            try:
                observer.checkpoint(0, scripts)
            except Refusal as refusal:
                assert str(refusal) in {"INCOMPLETE_VISIBILITY", "DATABASE_OBSERVATION_UNAVAILABLE"}
            else:
                raise AssertionError("An incomplete metadata custodian was accepted")
            observer.dba = "i02metadata@localhost"
            db.raw("DROP TRIGGER hidden_fixture_trigger")
            assert observer.checkpoint(0, scripts)[1] == []
            print("ACTUAL hidden trigger detected via separately privileged metadata; incomplete view refused", flush=True)
            db.scripts = scripts
            (root / "work").mkdir()
            factory_fixture(db, root, mysql_bin, daemon, {
                "targetEpoch": "a" * 64, "serverUuid": server_uuid, "schema": SCHEMA, "principal": MIGRATOR,
                "sqlMode": sql_mode, "port": str(port), "endpoint": "127.0.0.1", "datadir": str(root / "data") + "/",
            })
            _, prior = db.checkpoint(0, scripts)
            repo = SCRIPTS.parent
            runtime_files = ("f04-c3-runtime-grants.sql", "sec02b-audit-runtime-grant.sql",
                             "sec02c-staff-runtime-grants.sql", "sec02d-notice-runtime-grants.sql",
                             "sec02e-notification-runtime-grants.sql")
            last_runtime = set()

            def invoke(version, count):
                result = subprocess.run(
                    [jdk / "java", "-cp", str(root) + ":" + classpath, "CheckpointFixture",
                     root, str(port), server_uuid, version, str(count)], cwd=root, env=ENV, timeout=35,
                    stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
                if result.returncode:
                    raise AssertionError(f"Flyway checkpoint {version} exited {result.returncode}\n{result.stdout}")

            for rank, version in enumerate(policies.VERSIONS[1:], 1):
                assert db.checkpoint(rank - 1, scripts)[1] == prior
                db.data_checks(policies.preconditions(rank))
                secret = secrets.token_urlsafe(45) + "Aa1_"
                (root / "credential").write_text(secret)
                if rank == 23:
                    db.raw(f"GRANT SELECT ON {SCHEMA}.messages TO 'i02fixture'@'127.0.0.1'")
                    try:
                        db.issue(rank - 1, rank, secret)
                    except Refusal as refusal:
                        assert str(refusal) == "INVALID_GRANTS"
                    else:
                        raise AssertionError("Drift in the locked definer grant set was accepted")
                    db.raw(f"REVOKE SELECT ON {SCHEMA}.messages FROM 'i02fixture'@'127.0.0.1'")
                    print("ACTUAL unexpected migration grant refused before issuance", flush=True)
                db.issue(rank - 1, rank, secret)
                db.fence(CUSTODIANS, migration_login=False)
                db.activate()
                db.fence(CUSTODIANS, migration_login=True)
                invoke(version, 1)
                digest, history = db.checkpoint(rank, scripts)
                assert history[:-1] == prior and history[-1][6] == "i02fixture"
                db.data_checks(policies.transition_postconditions(rank))
                db.drain([])
                db.fence(CUSTODIANS, migration_login=False)
                db.revoke(rank - 1, rank, rank)
                if rank >= 19:
                    expected = authority.checkpoint_runtime([(repo / file).read_text() for file in runtime_files[:rank - 17]],
                                              SCHEMA, RUNTIME, rank)
                    db.raw(";\n".join(grant_sql("GRANT", expected - last_runtime, RUNTIME)))
                    assert db.direct_grants(locked=True, name=RUNTIME) == expected
                    last_runtime = expected
                assert db.checkpoint(rank, scripts) == (digest, history)
                print(f"ACTUAL {policies.VERSIONS[rank-1]} -> {version} schema={digest} "
                      f"history={sha(encode(history))} scripts={rank} "
                      f"triggers={len(db.rows('SELECT JSON_ARRAY(TRIGGER_NAME) FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA=DATABASE()'))}",
                      flush=True)
                prior = history
                if rank == 3:
                    db.raw("INSERT INTO users (name,email,role,status,reset_token,reset_token_expires_at) "
                           "VALUES ('Fixture One','one@example.invalid','STUDENT','ACTIVE','sample-token','2032-01-01'),"
                           "('Fixture Two','two@example.invalid','STUDENT','ACTIVE',NULL,NULL)")
                if rank == 10:
                    db.raw("INSERT INTO chat_rooms () VALUES (); "
                           "INSERT INTO chat_members (room_id,user_id) VALUES (1,1),(1,2);"
                           "INSERT INTO messages (room_id,sender_user_id,type,content) VALUES (1,1,'TEXT','synthetic')")
            secret = secrets.token_urlsafe(45) + "Aa1_"
            (root / "credential").write_text(secret)
            db.issue(27, 27, secret)
            configuration = root / "fixture-client.cnf"
            configuration.write_text(f"[client]\npassword={secret}\n")
            tcp = [db.client, f"--defaults-file={configuration}", "--no-login-paths", "--protocol=TCP",
                   "--host=127.0.0.1", f"--port={port}", "--user=i02fixture", f"--database={SCHEMA}",
                   "--ssl-mode=REQUIRED", "--batch", "--skip-column-names", "--connect-timeout=2"]
            login = [*tcp, "--execute=SELECT 1"]
            denied = subprocess.run(login, cwd=root, env=ENV, timeout=5, capture_output=True)
            assert denied.returncode != 0 and b"Account is locked" in denied.stderr
            db.activate()
            invoke(policies.VERSIONS[-1], 0)
            assert db.checkpoint(27, scripts)[1] == prior
            worker = subprocess.Popen([*tcp, "--execute=SELECT SLEEP(15)"], cwd=root, env=ENV,
                                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            try:
                ready = time.monotonic() + 5
                while not (sessions := [row for row in db.sessions()
                                        if row[1] == "i02fixture" and row[4] == "Query"]):
                    assert worker.poll() is None and time.monotonic() < ready
                    time.sleep(0.025)
                assert len(sessions) == 1 and sessions[0][3] == SCHEMA
                db.raw("REVOKE PROCESS ON *.* FROM 'i02observer'@'localhost'", schema=False)
                assert observer.rows("SELECT JSON_ARRAY(ID,USER) FROM information_schema.PROCESSLIST "
                                     "WHERE USER='i02fixture'", schema=False) == []
                try:
                    observer.sessions()
                except Refusal as refusal:
                    assert str(refusal) == "DATABASE_OBSERVATION_UNAVAILABLE"
                else:
                    raise AssertionError("The observer's filtered empty process list was accepted")
                db.raw("GRANT PROCESS ON *.* TO 'i02observer'@'localhost'", schema=False)
                assert [row[0] for row in observer.sessions() if row[1] == "i02fixture"] == [sessions[0][0]]
                print("ACTUAL PROCESS drift hid the session; observation refused until privilege restored", flush=True)
                try:
                    db.drain([])
                except Refusal as refusal:
                    assert str(refusal) == "UNEXPECTED_SESSION"
                else:
                    raise AssertionError("Uncorroborated connection was terminated")
                assert worker.poll() is None
                db.drain([sessions[0][0]])
                assert worker.wait(timeout=5) != 0 and not db.sessions()
            finally:
                if worker.poll() is None:
                    worker.kill()
                    worker.wait(timeout=5)
            db.revoke(27, 27, 27)
            refused = subprocess.run(login, cwd=root, env=ENV, timeout=5, capture_output=True)
            assert refused.returncode != 0 and (b"Account is locked" in refused.stderr or b"Access denied" in refused.stderr)
            print("ACTUAL unexpected session refusal, verified termination, revoked login denial", flush=True)

            db.raw("CREATE TABLE unrelated_drift (id INT) ENGINE=InnoDB")
            try:
                db.checkpoint(27, scripts)
            except Refusal as refusal:
                assert str(refusal) == "INVALID_SCHEMA"
            else:
                raise AssertionError("Schema drift was accepted")
            db.raw("DROP TABLE unrelated_drift; UPDATE flyway_schema_history SET success=0 WHERE installed_rank=22")
            try:
                db.checkpoint(27, scripts)
            except Refusal as refusal:
                assert str(refusal) == "INVALID_HISTORY"
            else:
                raise AssertionError("Failed history was accepted")
            db.activate()
            refused = subprocess.run(login, cwd=root, env=ENV, timeout=5, capture_output=True)
            assert refused.returncode != 0 and b"Access denied" in refused.stderr
            db.lock()
            db.fence(CUSTODIANS, migration_login=False)
            print("ACTUAL staged login locked; a late unlock could not restore the rotated credential", flush=True)
            lease_secret = secrets.token_urlsafe(45) + "Aa1_"
            configuration.write_text(f"[client]\npassword={lease_secret}\n")
            db.issue(27, 27, lease_secret)
            db.activate()
            alive = subprocess.run(login, cwd=root, env=ENV, timeout=5, capture_output=True)
            assert alive.returncode == 0
            configuration.chmod(0o600)
            db.target.update(hostname="127.0.0.1", endpoint="127.0.0.1", port=str(port), schema=SCHEMA,
                             serverUuid=server_uuid, datadir=datadir, version="8.4.13")
            # Match the production config, which carries only the generated password.
            configuration.write_text(f"[client]\npassword={lease_secret}\n")
            with patch.object(database, "protected", side_effect=lambda path: path.lstat()), patch.object(
                    database, "read", side_effect=lambda path: path.read_bytes()), patch.object(
                    database, "file_digest", side_effect=lambda path: sha(path.read_bytes())):
                def observe_leaf(expected):
                    db.migration_tls(lease_secret.encode(), configuration, ca, expected, openssl, sha(openssl.read_bytes()))
                observe_leaf(leaf_fingerprints[0])
                (root / "replacement.pem").replace(root / "server.pem")
                (root / "replacement.key").replace(root / "server.key")
                db.raw("ALTER INSTANCE RELOAD TLS", schema=False)
                try:
                    observe_leaf(leaf_fingerprints[0])
                except Refusal as refusal:
                    assert str(refusal) == "TLS_PEER_MISMATCH"
                else:
                    raise AssertionError("A different same-CA, same-target peer satisfied the old fingerprint")
                observe_leaf(leaf_fingerprints[1])
            print("ACTUAL authenticated TLS peer accepted, and same-CA leaf replacement rejected by old receipt", flush=True)
            attempt_id = str(uuid.uuid4())
            frozen = {"identity": {"attemptId": attempt_id, "claimId": str(uuid.uuid4()), "generation": "1",
                                   "authoritySha256": "a" * 64}, "database": {}, "target": db.target,
                      "custodians": CUSTODIANS, "current": "20261227.05", "next": "20261227.05"}
            (root / "containment").mkdir()
            (root / "invalidated").mkdir()
            (root / "containment" / (attempt_id + ".cleanup")).touch()
            reader, writer = os.pipe()
            try:
                with patch.object(launch, "AUDIT", root), patch.object(launch, "boottime", time.monotonic), patch.object(
                        launch, "protected", side_effect=lambda path, **_: path.lstat()), patch.object(
                        authority, "database_client", return_value=db):
                    deadline = authority.CredentialDeadline(type("Operation", (), {"remaining": lambda _: 1})(), 0)
                    authority.watch_lease(frozen, deadline, reader)
            finally:
                os.close(reader)
                os.close(writer)
            denied = subprocess.run(login, cwd=root, env=ENV, timeout=5, capture_output=True)
            assert denied.returncode != 0 and db.direct_grants(locked=True) == policies.grants(SCHEMA, 27)
            state = db.retired_state()
            assert state and (root / "containment" / f"{attempt_id}.retired-{state}").is_file()
            assert (root / "containment" / f"{attempt_id}.contained-20261227.05-{state}").is_file()
            print("ACTUAL MySQL lock, credential rotation, and privilege closure after simulated lease expiry", flush=True)
            print("ACTUAL all 27 steps, final no-op, exact grants and closure, schema drift and failed history", flush=True)
        finally:
            if sock.is_socket() and pid_file.exists() and int(pid_file.read_text()) == daemon.pid:
                result = subprocess.run([mysql_bin / "mysqladmin", "--no-defaults", "--no-login-paths",
                                         "--protocol=SOCKET", "--socket=" + str(sock), "--user=root", "shutdown"],
                                        cwd=root, env=ENV, timeout=15, capture_output=True)
                print("ACTUAL private-socket shutdown exit", result.returncode, flush=True)
            if daemon.poll() is None:
                try:
                    daemon.wait(timeout=12)
                except subprocess.TimeoutExpired:
                    daemon.terminate()
                    daemon.wait(timeout=12)
            print("ACTUAL owned process exit", daemon.returncode, flush=True)


if __name__ == "__main__":
    arguments = sys.argv[1:]
    containment_only = arguments[-1:] == ["--containment-only"]
    if containment_only:
        arguments.pop()
    if len(arguments) != 4:
        raise SystemExit("Usage: checkpoint_fixture.py PACKAGED_JAR MYSQL_BIN JAVA_BIN OPENSSL [--containment-only]")
    os.umask(0o077)
    run_fixture(*(Path(p).resolve(strict=True) for p in arguments), containment_only=containment_only)

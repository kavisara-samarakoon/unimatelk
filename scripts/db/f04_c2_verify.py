#!/usr/bin/env python3
"""Read-only F04-C2 phase gate for a qualified disposable MySQL instance."""

import argparse
from collections import defaultdict
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import uuid
import zlib

MIGRATIONS = Path(__file__).resolve().parents[2] / "src/main/resources/db/migration"
HISTORY = "flyway_schema_history"
FOUNDATION = "20261210.01"
SQL_MODE = ("ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,"
            "ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION")
BASE = "CREATE, ALTER, INSERT, INDEX, REFERENCES, SELECT"
HISTORY_UPDATE = "UPDATE (installed_rank)"
LEGACY_RESET = "UPDATE (reset_token, reset_token_expires_at)"
STAFF_UPDATE = ("UPDATE (credential_version, account_row_version, reset_token, reset_token_expires_at, "
                "reset_token_digest, reset_digest_expires_at)")
DEFINER_SELECT = {
    "auth_identity_cutover": "id, enforcement_at",
    "auth_staff_approval": "account_id",
    "auth_legacy_recovery_barrier": "account_id, cleared_at",
    "auth_migration_baseline": "account_id, email, baseline_version, captured_at, provenance_reference, completed_at",
    "users": ("id, sign_in_email, credential_version, account_row_version, reset_token, reset_token_expires_at, "
              "reset_token_digest, reset_digest_expires_at, identity_hold, email_verified_at, auth_provider, role, status, deleted_at"),
}
EARLY_TRIGGERS = {"auth_identity_cutover", "auth_migration_baseline"}
LATE_TRIGGERS = EARLY_TRIGGERS | {"auth_staff_approval", "auth_legacy_recovery_barrier"}

# Current history, account locked, grant policy.
PHASES = {
    "bootstrap": (None, False, "baseline"),
    "history-ready": (None, False, "history"),
    "v3-ready": ("1", False, "history"),
    "foundation-ready": ("3", False, "legacy"),
    "window1-closed": (FOUNDATION, False, "early"),
    "window1-open": (FOUNDATION, False, "window1"),
    "window1-drained": ("20261210.04", False, "window1-handoff"),
    "window1-revoked": ("20261210.04", False, "late"),
    "window2-closed": ("20261210.05", False, "terminal"),
    "window2-open": ("20261210.05", False, "window2"),
    "window2-drained": ("20261210.06", False, "window2"),
    "window2-revoked": ("20261210.06", False, "terminal"),
    "acc-c-locked": ("20261210.06", True, "definer"),
    "availability-ready": ("20261210.06", False, "availability"),
    "validate-latest": ("20261211.01", False, "validate"),
    "pre-lock": ("20261211.01", False, "definer"),
    "locked": ("20261211.01", True, "definer"),
}


class Rejected(Exception):
    pass


def private_path(path):
    return path.stat().st_uid == os.getuid() and not path.stat().st_mode & 0o077


def inputs(args):
    socket = args.socket.resolve(strict=True)
    directory = socket.parent
    temp = Path("/tmp").resolve()
    data = args.datadir.resolve(strict=True)
    config = args.defaults_file
    if (directory == temp or not directory.is_relative_to(temp) or not private_path(directory)
            or data.parent != directory or not data.is_dir() or not private_path(data)
            or not stat.S_ISSOCK(socket.stat().st_mode)):
        raise Rejected("Socket and datadir must belong to the same private temporary MySQL instance.")
    if config.is_symlink() or not config.is_file() or not private_path(config):
        raise Rejected("Use a regular DBA client option file accessible only by its owner.")
    if not re.fullmatch(r"\[client\]\nuser=[A-Za-z0-9_]+\npassword=[^\r\n]+\n?", config.read_text()):
        raise Rejected("The protected client option file must supply only user and password.")
    if not re.fullmatch(r"[a-z0-9_]{1,53}_disposable", args.schema):
        raise Rejected("Use an explicitly named local fixture schema ending in _disposable.")
    if not re.fullmatch(r"[A-Za-z0-9_]{1,32}", args.user) or args.user.lower() == "root":
        raise Rejected("Use a non-root migration account name.")
    if args.port == 3306 or not 0 < args.port < 65536:
        raise Rejected("Specify the independently verified non-default port.")
    server_uuid = str(uuid.UUID(args.server_uuid))
    if ("server-uuid=" + server_uuid) not in (data / "auto.cnf").read_text().splitlines():
        raise Rejected("Server UUID disagrees with the disposable datadir.")
    return socket, data, server_uuid


def sql_rows(args, socket, sql):
    client = [str(args.mysql.resolve(strict=True)), "--defaults-file=" + str(args.defaults_file.resolve()),
              "--no-login-paths", "--protocol=SOCKET", "--socket=" + str(socket), "--batch", "--raw",
              "--skip-column-names", "--connect-timeout=5"]
    env = {key: value for key, value in os.environ.items() if not key.startswith("MYSQL")}
    result = subprocess.run(client, input=sql, text=True, capture_output=True, timeout=20, env=env)
    if result.returncode:
        match = re.search(r"ERROR (\d+) \(([A-Z0-9]{5})\)", result.stderr)
        diagnostic = f"MySQL {match[1]} SQLSTATE {match[2]}." if match else "No safe client diagnostic available."
        raise Rejected("DBA audit query failed. " + diagnostic)
    return result.stdout.splitlines()


def snapshot(args, socket, identity):
    schema, user = args.schema, args.user
    version, build, server_uuid, port, datadir, log_bin, binlog_format, trust, dba, mandatory, bind, mode, process = identity
    if (version != "8.4.13" or not build or server_uuid != args.server_uuid.lower()
            or port != args.port or Path(datadir) != args.datadir.resolve()
            or bind != "127.0.0.1" or mode != SQL_MODE or
            (log_bin, binlog_format, trust) != (1, "ROW", 0)):
        raise Rejected("Connected server did not match the qualified identity and binlog policy.")
    if process != 1:
        raise Rejected("The DBA audit account needs direct PROCESS to prove other sessions are absent.")
    query = f"""
        SELECT JSON_ARRAY('schema', SCHEMA_NAME) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME='{schema}';
        SELECT JSON_ARRAY('account', Host, account_locked, ssl_type) FROM mysql.user WHERE User='{user}' ORDER BY Host;
        SELECT JSON_ARRAY('role', FROM_USER, FROM_HOST, TO_HOST) FROM mysql.role_edges WHERE TO_USER='{user}';
        SELECT JSON_ARRAY('proxy', User, Host, Proxied_user, Proxied_host) FROM mysql.proxies_priv
            WHERE User='{user}' OR Proxied_user='{user}';
        SELECT JSON_ARRAY('session', ID, USER, HOST)
            FROM information_schema.PROCESSLIST WHERE USER='{user}' ORDER BY ID;
        SELECT JSON_ARRAY('object', TABLE_NAME, TABLE_TYPE) FROM information_schema.TABLES
            WHERE TABLE_SCHEMA='{schema}' ORDER BY TABLE_NAME;
        SELECT JSON_ARRAY('routine', ROUTINE_NAME) FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA='{schema}';
        SELECT JSON_ARRAY('event', EVENT_NAME) FROM information_schema.EVENTS WHERE EVENT_SCHEMA='{schema}';
        SELECT JSON_ARRAY('trigger', TRIGGER_NAME, EVENT_OBJECT_TABLE, ACTION_TIMING, EVENT_MANIPULATION,
                          DEFINER, ACTION_ORDER, SQL_MODE, ACTION_STATEMENT)
            FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA='{schema}' ORDER BY TRIGGER_NAME;
    """
    result = defaultdict(list)
    for line in sql_rows(args, socket, query):
        key, *fields = json.loads(line)
        result[key].append(fields)
    if result["account"] and any(row[0] == "127.0.0.1" for row in result["account"]):
        result["grants"] = sql_rows(args, socket, f"SHOW GRANTS FOR '{user}'@'127.0.0.1';")
    if [HISTORY, "BASE TABLE"] in result["object"]:
        query = (f"SELECT JSON_ARRAY(installed_rank, version, type, script, checksum, installed_by, success)"
                 f" FROM {schema}.{HISTORY} ORDER BY installed_rank;")
        result["history"] = [json.loads(line) for line in sql_rows(args, socket, query)]
    result["identity"] = {"version": version, "build": build, "uuid": server_uuid, "port": port, "datadir": datadir,
                          "log_bin": log_bin, "binlog_format": binlog_format, "trust": trust, "dba": dba,
                          "mandatory_roles": mandatory, "bind_address": bind, "sql_mode": mode, "dba_process": True}
    if args.closed_id:
        ids = ",".join(str(i) for i in args.closed_id)
        query = f"SELECT ID FROM information_schema.PROCESSLIST WHERE ID IN ({ids}) ORDER BY ID;"
        result["remaining_captured_ids"] = [int(line) for line in sql_rows(args, socket, query)]
    return result


def privilege_set(privileges, scope):
    records = set()
    for token in re.split(r",\s*(?![^()]*\))", privileges):
        match = re.fullmatch(r"([A-Z][A-Z_ ]*)(?: \(([^()]+)\))?", token.strip())
        if not match:
            raise Rejected("An effective grant could not be matched to the phase inventory.")
        verb, columns = match.groups()
        for column in columns.split(",") if columns else [""]:
            records.add((scope, verb, column.strip().strip(chr(96))))
    return records


def actual_grants(lines, user):
    grants = set()
    for line in lines:
        match = re.fullmatch(r"GRANT (.+) ON (\S+) TO " + re.escape(
            f"{chr(96)}{user}{chr(96)}@{chr(96)}127.0.0.1{chr(96)}"), line)
        if not match:
            raise Rejected("Unexpected role, grant option, proxy, or unrecognized grant statement.")
        privilege, scope = match.groups()
        if (privilege, scope) != ("USAGE", "*.*"):
            grants |= privilege_set(privilege, scope)
    return grants


def expected_grants(schema, policy):
    quoted = chr(96) + schema + chr(96)
    schema_scope = chr(96) + schema.replace("_", chr(92) + "_") + chr(96) + ".*"
    grants = set()

    def add(privileges, table=None):
        scope = f"{quoted}.{chr(96)}{table}{chr(96)}" if table else schema_scope
        grants.update(privilege_set(privileges, scope))

    if policy in {"baseline", "history", "legacy", "early", "window1", "window1-handoff", "late", "terminal", "window2"}:
        add(BASE)
    if policy in {"history", "legacy", "early", "window1", "window1-handoff", "late", "terminal", "window2", "availability"}:
        add(HISTORY_UPDATE, HISTORY)
    if policy == "legacy":
        add(LEGACY_RESET, "users")
    if policy in {"early", "window1"}:
        for table in EARLY_TRIGGERS:
            add("TRIGGER", table)
    if policy in {"window1-handoff", "late", "terminal", "window2"}:
        for table in LATE_TRIGGERS:
            add("TRIGGER", table)
    if policy in {"terminal", "window2"}:
        add("TRIGGER", "users")
    if policy in {"window1", "window1-handoff"}:
        add("TRIGGER")
    if policy in {"window1", "window1-handoff", "window2"}:
        grants.update(privilege_set("SUPER", "*.*"))
    # Staff approval starts invoking these writes as soon as window 1 finishes.
    if policy in {"early", "window1", "window1-handoff", "late", "terminal", "window2",
                  "definer", "availability", "validate"}:
        add(STAFF_UPDATE, "users")
    if policy in {"definer", "availability", "validate"}:
        for table, columns in DEFINER_SELECT.items():
            add("TRIGGER, SELECT (" + columns + ")", table)
    if policy == "availability":
        add("ALTER, CREATE, INSERT, UPDATE", "users")
        add("SELECT, INSERT", HISTORY)
    if policy == "validate":
        add("SELECT", HISTORY)
    return grants


def expected_migrations():
    records = []
    for source in MIGRATIONS.glob("V*__*.sql"):
        version = source.name.split("__", 1)[0][1:].replace("_", ".")
        contents = source.read_text(encoding="utf-8-sig")
        checksum = zlib.crc32(contents.replace("\n", "").encode())
        if checksum >= 2**31:
            checksum -= 2**32
        records.append((version, source.name, checksum, contents))
    return sorted(records, key=lambda row: tuple(map(int, row[0].split("."))))


def verify_phase(args, state):
    current, locked, policy = PHASES[args.phase]
    if state["schema"] != [[args.schema]]:
        raise Rejected("Expected the exact pre-created schema.")
    if state["account"] != [["127.0.0.1", "Y" if locked else "N", "ANY"]]:
        raise Rejected("Account host, uniqueness, TLS requirement or lock state differs.")
    if state["role"] or state["proxy"] or state["identity"]["mandatory_roles"]:
        raise Rejected("Unexpected direct/inherited role or proxy path.")
    if state["session"] or state["remaining_captured_ids"]:
        raise Rejected("Session closure could not be proved. Keep writers stopped and escalate.")
    actual = actual_grants(state["grants"], args.user)
    expected = expected_grants(args.schema, policy)
    state["missing_grants"] = sorted(expected - actual)
    state["unexpected_grants"] = sorted(actual - expected)
    if actual != expected:
        raise Rejected("Effective grants differ from the exact phase inventory.")
    expected_history = []
    expected_triggers = []
    migrations = expected_migrations()
    if len(migrations) != 18:
        raise Rejected("Expected the qualified inventory of 18 migration files.")
    for version, script, checksum, contents in migrations:
        if current is None or tuple(map(int, version.split("."))) > tuple(map(int, current.split("."))):
            break
        expected_history.append((version, script, checksum))
        for match in re.finditer(r"CREATE TRIGGER (\w+) (BEFORE|AFTER) (INSERT|UPDATE|DELETE) ON (\w+)"
                                 r"\s+FOR EACH ROW\s+(BEGIN[\s\S]+?)//", contents):
            trigger, timing, event, table, body = match.groups()
            expected_triggers.append([trigger, table, timing, event, f"{args.user}@127.0.0.1", 1, SQL_MODE, body.strip()])
    history = [[rank, version, kind, script, checksum, success]
               for rank, version, kind, script, checksum, _, success in state["history"]]
    if history != [[rank, row[0], "SQL", row[1], row[2], 1] for rank, row in enumerate(expected_history, 1)]:
        raise Rejected("Flyway history differs from the exact packaged checkpoint. Stop and inspect.")
    triggers = [[*fields[:-1], fields[-1].strip()] for fields in state["trigger"]]
    if triggers != sorted(expected_triggers):
        raise Rejected("Trigger metadata, definer or body differs from the packaged checkpoint.")
    if current is None and (state["routine"] or state["event"] or
            state["object"] != ([] if args.phase == "bootstrap" else [[HISTORY, "BASE TABLE"]])):
        raise Rejected("The bootstrap checkpoint contains unexpected schema objects.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("phase", choices=PHASES)
    parser.add_argument("--mysql", required=True, type=Path)
    parser.add_argument("--defaults-file", required=True, type=Path)
    parser.add_argument("--socket", required=True, type=Path)
    parser.add_argument("--datadir", required=True, type=Path)
    parser.add_argument("--port", required=True, type=int)
    parser.add_argument("--server-uuid", required=True)
    parser.add_argument("--schema", required=True)
    parser.add_argument("--user", required=True)
    parser.add_argument("--closed-id", action="append", type=int, default=[])
    args = parser.parse_args()
    record = {"phase": args.phase, "schema": args.schema, "migration_account": args.user + "@127.0.0.1"}
    try:
        socket, _, _ = inputs(args)
        identity, = sql_rows(args, socket, """SELECT JSON_ARRAY(@@version, @@version_comment, @@server_uuid,
            @@port, @@datadir, @@global.log_bin, @@global.binlog_format, @@global.log_bin_trust_function_creators,
            CURRENT_USER(), @@global.mandatory_roles, @@global.bind_address, @@session.sql_mode,
            (SELECT COUNT(*) FROM information_schema.USER_PRIVILEGES
             WHERE GRANTEE = CONCAT(QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',1)), '@',
                                     QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',-1)))
               AND PRIVILEGE_TYPE = 'PROCESS'));""")
        state = snapshot(args, socket, json.loads(identity))
        record["state"] = state
        verify_phase(args, state)
        record["result"] = "Passed"
    except Rejected as error:
        record.update(result="Failed", reason=str(error))
    except (OSError, ValueError, subprocess.SubprocessError):
        record.update(result="Failed", reason="Could not independently verify the local instance and complete the DBA audit.")
    print(json.dumps(record, indent=2, sort_keys=True))
    return 0 if record["result"] == "Passed" else 1


if __name__ == "__main__":
    raise SystemExit(main())


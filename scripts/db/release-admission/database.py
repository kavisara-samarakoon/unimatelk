"""DBA socket observations and narrowly scoped actions for release migrations."""

import json
import os
from pathlib import Path
import re
import socket
import stat
import subprocess
import sys
import time

from checkpoints import HISTORY, HISTORY_DDL, grants, history_prefix, invariant_queries, tables, verify_triggers
from launch import (Refusal, bounded_command, connect_epoch, encode, file_digest, is_digest,
                    mysql_process, path_identity, protected, read, require, sha)


def principal(value):
    require(isinstance(value, str)
            and re.fullmatch(r"[a-zA-Z0-9_]{1,32}@[a-z0-9.\-]{1,253}", value), "INVALID_TARGET")
    return tuple(value.split("@"))


def account(value):
    user, host = principal(value)
    return f"'{user}'@'{host}'"


def mysql_unescape(value):
    mapping = {"0": "\x00", "n": "\n", "t": "\t", "r": "\r", "\\": "\\"}
    return re.sub(r"\\([0ntr\\])", lambda match: mapping[match[1]], value)


def grant_atoms(lines, name):
    user, host = principal(name)
    atoms = set()
    target = f"`{user}`@`{host}`"
    for line in lines:
        match = re.fullmatch(r"GRANT (.+) ON (\*\.\*|`[a-zA-Z0-9_\\]+`\.(?:\*|`\w+`)) TO " + re.escape(target), line)
        require(match is not None, "INVALID_GRANTS")
        rights, scope = match.groups()
        if rights == "USAGE" and scope == "*.*":
            continue
        rights = re.split(r",\s*(?![^()]*\))", rights)
        for right in rights:
            privilege = re.fullmatch(r"([A-Z][A-Z_ ]*)(?: \(([a-zA-Z0-9_`, ]+)\))?", right)
            require(privilege is not None, "INVALID_GRANTS")
            name, columns = privilege.groups()
            for column in columns.split(",") if columns else (None,):
                atom = (scope, name, column.strip().strip("`") if column else None)
                require(atom not in atoms, "INVALID_GRANTS")
                atoms.add(atom)
    require(bool(lines), "INVALID_GRANTS")
    return atoms


def grant_sql(action, atoms, principal_name):
    require(action in {"GRANT", "REVOKE"}, "INVALID_GRANTS")
    by_privilege = {}
    for scope, privilege, column in atoms:
        by_privilege.setdefault((scope, privilege), []).append(column)
    # MySQL requires CREATE in the same statement as all other privileges
    # granted on a table which does not exist yet. Keep column grants separate.
    if action == "GRANT":
        for scope, privilege in sorted(list(by_privilege)):
            if privilege == "CREATE" and not scope.endswith(".*"):
                group = sorted(k for k in by_privilege if k[0] == scope and by_privilege[k] == [None])
                require((scope, "CREATE") in group, "INVALID_GRANTS")
                yield f"GRANT {', '.join(right for _, right in group)} ON {scope} TO {account(principal_name)}"
                for key in group:
                    del by_privilege[key]
    for (scope, privilege), columns in sorted(by_privilege.items()):
        direction = "TO" if action == "GRANT" else "FROM"
        for column in sorted(col for col in columns if col is not None):
            yield f"{action} {privilege} (`{column}`) ON {scope} {direction} {account(principal_name)}"
        if None in columns:
            yield f"{action} {privilege} ON {scope} {direction} {account(principal_name)}"


def runtime_grants(sources, schema, name):
    user, host = principal(name)
    statements = []
    for source in sources:
        sql = " ".join(line for line in source.splitlines() if not line.lstrip().startswith("--"))
        for statement in sql.split(";"):
            if statement.strip():
                statements.append(" ".join(statement.split())
                                  .replace("`unimatelk_c3_disposable`", f"`{schema}`")
                                  .replace("'f04c3_runtime'@'127.0.0.1'", f"`{user}`@`{host}`")
                                  .replace("`f04c3_runtime`@`127.0.0.1`", f"`{user}`@`{host}`"))
    return grant_atoms(statements, name)


class Database:
    def __init__(self, configuration, target, work, remaining, *, observer=False):
        self.schema, self.migrator = target["schema"], target["principal"]
        self.work, self.remaining, self.target = work, remaining, target
        self.admin = configuration["observer" if observer else "admin"]
        self.dba = configuration["admin"]
        self.observer = observer
        self.socket = Path(configuration["socket"])
        self.datadir = Path(target["datadir"])
        self.client = Path(configuration["client"])
        self.ingress = configuration["ingress"]
        require(configuration["admin"] != configuration["observer"]
                and self.admin != self.migrator and self.admin.endswith("@localhost")
                and self.ingress in {"localhost", "127.0.0.1", target["endpoint"]}
                and re.fullmatch(r"[a-zA-Z0-9_]{1,64}", self.schema)
                and self.schema.lower() not in {"mysql", "sys", "information_schema", "performance_schema"},
                "INVALID_TARGET")
        self.remaining()
        require(file_digest(self.client) == configuration["clientSha256"], "INVALID_TARGET")
        self.remaining()
        self.pid, epoch = connect_epoch(self.socket, self.datadir)
        require(epoch == target["targetEpoch"], "INVALID_TARGET")
        exe = Path(os.readlink(Path("/proc") / str(self.pid) / "exe"))
        require(file_digest(exe) == configuration["serverSha256"], "INVALID_TARGET")
        auto_cnf = self.datadir / "auto.cnf"
        require(path_identity(auto_cnf, stat.S_ISREG) and auto_cnf.stat().st_size < 4096
                and f"server-uuid={target['serverUuid']}" in auto_cnf.read_text().splitlines(), "INVALID_TARGET")
        self.verify_server()

    def epoch(self):
        require(mysql_process(self.socket, self.datadir, self.pid) == self.target["targetEpoch"], "INVALID_TARGET")

    def raw(self, query, schema=True):
        return self._query(query, schema, self.admin)

    def _query(self, query, schema, actor):
        self.remaining()
        self.epoch()
        args = [self.client, "--no-defaults", "--no-login-paths", "--protocol=SOCKET",
                "--socket=" + str(self.socket), "--user=" + principal(actor)[0], "--batch", "--skip-column-names",
                "--skip-reconnect", "--local-infile=0", "--binary-mode", "--connect-timeout=2",
                "--default-character-set=utf8mb4"]
        if schema:
            args.append("--database=" + self.schema)
        try:
            identity = ("SELECT JSON_ARRAY(CURRENT_USER(),CAST(CURRENT_ROLE() AS CHAR CHARACTER SET utf8mb4),"
                        "@@proxy_user,@@mandatory_roles);\n")
            output = bounded_command(args, self.work, ("SET SESSION time_zone='+00:00';\n" + identity + query + ";\n").encode(),
                                     512 * 1024, self.remaining, parent_bound=sys.platform == "linux")
        except Refusal as failure:
            if str(failure) in {"DEADLINE_EXPIRED", "INVALID_TIME", "AUTHORITY_MISMATCH"}:
                raise
            raise Refusal("DATABASE_OBSERVATION_UNAVAILABLE") from None
        except (OSError, subprocess.SubprocessError):
            raise Refusal("DATABASE_OBSERVATION_UNAVAILABLE") from None
        self.epoch()
        self.remaining()
        rows = [[mysql_unescape(value) for value in line.split("\t")]
                for line in output.decode("utf-8").split("\n") if line]
        require(rows and json.loads(rows[0][0]) == [actor, "NONE", None, ""], "INVALID_TARGET")
        return rows[1:]

    def rows(self, select, schema=True):
        return [json.loads(row[0]) for row in self.raw(select, schema)]

    def _metadata_rows(self, query):
        # Fixed inventory queries only. Observer never receives the DBA's TRIGGER or EVENT grants.
        return [json.loads(row[0]) for row in self._query(query, True, self.dba)]

    def _inventory(self, query, actor, *, schema=False, metadata=False):
        # Keep the grant proof and inventory on one client with reconnect disabled.
        identity = ("SELECT JSON_ARRAY(CURRENT_USER(),CAST(CURRENT_ROLE() AS CHAR CHARACTER SET utf8mb4),"
                    "@@proxy_user,@@mandatory_roles,CONNECTION_ID(),DATABASE(),"
                    "@@partial_revokes,@@performance_schema)")
        start = '["inventory begin"]'
        end = '["inventory end"]'
        prefix = ""
        if metadata:
            # Hold the grant-table read locks across USE, both grant reads, and the
            # filtered metadata reads. USE refreshes the effective schema grants.
            prefix = ("SET SESSION lock_wait_timeout=2, wait_timeout=2, net_write_timeout=2;"
                      " LOCK TABLES mysql.user READ, mysql.db READ,"
                      "mysql.tables_priv READ, mysql.columns_priv READ, mysql.procs_priv READ,"
                      "mysql.global_grants READ, mysql.role_edges READ, mysql.default_roles READ,"
                      "mysql.proxies_priv READ; USE `" + self.schema + "`; ")
        rows = self._query(
            f"{prefix}{identity}; SHOW GRANTS; SELECT '{start}'; {query}; "
            f"SELECT '{end}'; SHOW GRANTS; {identity}", schema or metadata, actor)
        require(len(rows) >= 6 and len(rows[0]) == 1 and rows[0] == rows[-1]
                and rows.count([start]) == rows.count([end]) == 1, "INCOMPLETE_VISIBILITY")
        session = json.loads(rows[0][0])
        require(type(session) is list and len(session) == 8 and session[:4] == [actor, "NONE", None, ""]
                and type(session[4]) is int and session[4] > 0
                and session[5:] == [self.schema if schema or metadata else None, 0, 1], "INCOMPLETE_VISIBILITY")
        first, last = rows.index([start]), rows.index([end])
        require(first < last and rows[1:first] == rows[last + 1:-1], "INCOMPLETE_VISIBILITY")
        rights = self._visibility(rows[1:first], actor)
        if metadata:
            require({"SELECT", "TRIGGER", "EVENT"} <= rights.get(self.schema_scope, set())
                    and "SHOW_ROUTINE" in rights.get("*.*", set()), "INCOMPLETE_VISIBILITY")
        elif schema:
            require("SELECT" in rights.get(self.schema_scope, set()) | rights.get("*.*", set()),
                    "INCOMPLETE_VISIBILITY")
        else:
            require("PROCESS" in rights.get("*.*", set()), "INCOMPLETE_VISIBILITY")
        return rows[first + 1:last]

    def _visibility(self, lines, actor):
        user, host = principal(actor)
        suffix = f" TO `{user}`@`{host}`"
        rights = {}
        for (line,) in lines:
            if actor == self.dba:
                line = line.removesuffix(" WITH GRANT OPTION")
            require(line.startswith("GRANT ") and line.endswith(suffix), "INCOMPLETE_VISIBILITY")
            grant = line[6:-len(suffix)]
            scopes = grant.rsplit(" ON ", 1)
            require(len(scopes) == 2, "INCOMPLETE_VISIBILITY")
            atoms, scope = scopes
            # Whole-object privileges are evidence of complete visibility. Column grants are not.
            privileges = set(re.split(r",\s*(?![^()]*\))", atoms))
            rights.setdefault(scope, set()).update(privileges)
        if actor != self.dba:
            require(all(privileges <= (
                {"USAGE", "PROCESS", "XA_RECOVER_ADMIN"} if scope == "*.*" else
                {"SELECT"} if scope in {self.schema_scope, "`performance_schema`.*"}
                or scope.startswith("`performance_schema`.`") else set())
                for scope, privileges in rights.items()), "INVALID_GRANTS")
        return rights

    @property
    def schema_scope(self):
        return f"`{self.schema.replace('_', chr(92) + '_')}`.*"

    def _metadata_inventory(self, query):
        return [json.loads(row[0]) for row in self._inventory(query, self.dba, metadata=True)]

    def empty_schema(self):
        empty = self._metadata_inventory("""SELECT JSON_ARRAY(
            (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE()),
            (SELECT COUNT(*) FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA=DATABASE()),
            (SELECT COUNT(*) FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA=DATABASE()),
            (SELECT COUNT(*) FROM information_schema.EVENTS WHERE EVENT_SCHEMA=DATABASE()))""")
        return empty == [[0, 0, 0, 0]]

    def verify_server(self):
        observed = self.rows("""SELECT JSON_ARRAY(CURRENT_USER(), CAST(CURRENT_ROLE() AS CHAR CHARACTER SET utf8mb4), @@proxy_user,
          @@server_uuid, @@port, @@version, @@version_comment, @@version_compile_os, @@version_compile_machine,
          @@datadir, @@socket, @@global.sql_mode, @@session.sql_mode, @@lower_case_table_names,
          @@global.log_bin, @@session.sql_log_bin, @@global.binlog_format, @@session.binlog_format,
          @@log_bin_trust_function_creators, @@mandatory_roles, @@partial_revokes, @@global.event_scheduler,
          @@global.require_secure_transport, @@global.skip_name_resolve, @@global.time_zone,
          @@global.default_storage_engine)""", schema=False)
        t = self.target
        require(len(observed) == 1, "INVALID_TARGET")
        row = observed[0]
        require(row[:21] == [self.admin, "NONE", None, t["serverUuid"], int(t["port"]), "8.4.13",
                            "MySQL Community Server - GPL", "Linux", "x86_64", t["datadir"], str(self.socket),
                            t["sqlMode"], t["sqlMode"], 0, 1, 1, "ROW", "ROW", 0, "", 0]
                and row[21] in {"OFF", "DISABLED"} and row[22:] == [1, 1, "+00:00", "InnoDB"], "INVALID_TARGET")

    def identity_rows(self, name):
        user, _ = principal(name)
        subject = f"'{user}'"
        return self._metadata_rows(f"""SELECT JSON_ARRAY(Host, account_locked, ssl_type, plugin, password_expired)
          FROM mysql.user WHERE User={subject}"""), self._metadata_rows(f"""
          SELECT JSON_ARRAY(
            (SELECT COUNT(*) FROM mysql.role_edges WHERE TO_USER={subject} OR FROM_USER={subject}),
            (SELECT COUNT(*) FROM mysql.default_roles WHERE USER={subject} OR DEFAULT_ROLE_USER={subject}),
            (SELECT COUNT(*) FROM mysql.proxies_priv WHERE User={subject} OR Proxied_user={subject}))""")

    def direct_grants(self, locked, name=None):
        name = name or self.migrator
        identities, indirect = self.identity_rows(name)
        host = principal(name)[1]
        require(len(identities) == 1 and identities[0][:4] == [
            host, "Y" if locked else "N", "ANY", "caching_sha2_password"]
            and (locked or identities[0][4] == "N") and indirect == [[0, 0, 0]], "INVALID_GRANTS")
        result = self._query(f"SHOW GRANTS FOR {account(name)}", False, self.dba)
        return grant_atoms([row[0] for row in result], name)

    def sessions(self):
        # INNODB_TRX requires effective PROCESS and raises on insufficient privilege.
        # The same connection then reads PROCESSLIST, which would silently filter.
        rows = self._inventory("""SELECT JSON_ARRAY(COUNT(*)) FROM information_schema.INNODB_TRX;
          SELECT JSON_ARRAY(ID,USER,HOST,DB,COMMAND)
          FROM information_schema.PROCESSLIST WHERE ID<>CONNECTION_ID() ORDER BY ID""", self.admin)
        require(rows, "INCOMPLETE_VISIBILITY")
        proof = json.loads(rows[0][0])
        require(type(proof) is list and len(proof) == 1 and type(proof[0]) is int and proof[0] >= 0,
                "INCOMPLETE_VISIBILITY")
        return [json.loads(row[0]) for row in rows[1:]]

    def fence(self, custodians, migration_login):
        require(isinstance(custodians, list) and self.admin in custodians and self.migrator not in custodians,
                "WRITER_FENCE_UNPROVED")
        allowed = set(custodians)
        for authority in allowed:
            require(principal(authority)[1] == "localhost", "WRITER_FENCE_UNPROVED")
        if migration_login:
            allowed.add(self.migrator)
        actual = self._metadata_rows("""SELECT JSON_ARRAY(User, Host) FROM mysql.user WHERE account_locked='N'""")
        require({f"{user}@{host}" for user, host in actual} == allowed and not self.sessions(),
                "WRITER_FENCE_UNPROVED")
        server_work = self._inventory("""SELECT JSON_ARRAY(
          (SELECT COUNT(*) FROM performance_schema.replication_connection_status),
          (SELECT COUNT(*) FROM performance_schema.replication_applier_status),
          (SELECT COUNT(*) FROM information_schema.INNODB_TRX),
          (SELECT COUNT(*) FROM performance_schema.metadata_locks WHERE LOCK_STATUS='PENDING'),
          @@performance_schema,
          (SELECT COUNT(*) FROM performance_schema.setup_instruments
           WHERE NAME='wait/lock/metadata/sql/mdl' AND ENABLED='YES'))""", self.admin)
        require([json.loads(row[0]) for row in server_work] == [[0, 0, 0, 0, 1, 1]]
                and self.raw("XA RECOVER", schema=False) == [],
                "WRITER_FENCE_UNPROVED")

    def checkpoint(self, rank, scripts):
        observed_tables = self._metadata_inventory("""SELECT JSON_ARRAY(TABLE_NAME, TABLE_TYPE, ENGINE)
            FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() ORDER BY BINARY TABLE_NAME""")
        require(observed_tables == [[name, "BASE TABLE", "InnoDB"] for name in tables(rank)], "INVALID_SCHEMA")
        schema = self._metadata_inventory("""SELECT JSON_ARRAY(DEFAULT_CHARACTER_SET_NAME, DEFAULT_COLLATION_NAME)
            FROM information_schema.SCHEMATA WHERE SCHEMA_NAME=DATABASE()""")
        require(schema == [["utf8mb4", "utf8mb4_0900_ai_ci"]], "INVALID_SCHEMA")
        definitions = []
        for name in tables(rank):
            [[observed, ddl]] = self._inventory(f"SHOW CREATE TABLE `{name}`", self.admin, schema=True)
            require(observed == name, "INVALID_SCHEMA")
            if name == HISTORY:
                require(ddl == HISTORY_DDL, "INVALID_HISTORY")
            # AUTO_INCREMENT allocation changes with data. All structural options stay in the fingerprint.
            ddl = re.sub(r"(?m)^(\) ENGINE=InnoDB) AUTO_INCREMENT=[0-9]+(?= )", r"\1", ddl)
            definitions.append([name, ddl])
        others = self._metadata_inventory("""SELECT JSON_ARRAY(
            (SELECT COUNT(*) FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA=DATABASE()),
            (SELECT COUNT(*) FROM information_schema.EVENTS WHERE EVENT_SCHEMA=DATABASE()))""")
        require(others == [[0, 0]], "INVALID_SCHEMA")
        triggers = self._metadata_inventory("""SELECT JSON_ARRAY(TRIGGER_NAME, EVENT_OBJECT_TABLE, ACTION_TIMING,
            EVENT_MANIPULATION, ACTION_ORDER, ACTION_STATEMENT, DEFINER, SQL_MODE, CHARACTER_SET_CLIENT,
            COLLATION_CONNECTION, DATABASE_COLLATION) FROM information_schema.TRIGGERS
            WHERE TRIGGER_SCHEMA=DATABASE() ORDER BY BINARY TRIGGER_NAME""")
        verify_triggers(triggers, rank, scripts, self.migrator, self.target["sqlMode"], schema[0][1])
        self.data_checks(invariant_queries(rank))
        history_rows = self._inventory("""SELECT JSON_ARRAY(installed_rank,version,description,type,script,checksum,
            installed_by,CAST(installed_on AS CHAR),execution_time,CAST(success AS SIGNED))
            FROM flyway_schema_history ORDER BY installed_rank LIMIT 28""", self.admin, schema=True)
        history = [json.loads(row[0]) for row in history_rows]
        history_prefix(history, rank, scripts)
        return sha(encode([schema, definitions, triggers])), history

    def data_checks(self, predicates):
        if predicates:
            require(self.rows("SELECT JSON_ARRAY(" + ",".join(predicates) + ")") == [[1] * len(predicates)],
                    "INVALID_CHECKPOINT_DATA")

    def migration_tls(self, password, config, ca, expected_leaf, openssl, openssl_digest):
        # The independent TCP session uses its own client and trust configuration.
        self.remaining()
        require(is_digest(expected_leaf) and is_digest(openssl_digest), "INVALID_TARGET")
        openssl = Path(openssl)
        require(file_digest(openssl) == openssl_digest, "INVALID_TARGET")
        t = self.target
        observed = socket.getaddrinfo(t["hostname"], int(t["port"]), type=socket.SOCK_STREAM)
        require(observed and {info[4][0] for info in observed} == {t["endpoint"]}, "INVALID_TARGET")
        secret = password.decode("ascii")
        require(re.fullmatch(r"[A-Za-z0-9_-]{64}", secret), "INVALID_ADMISSION")
        self.epoch()
        self.remaining()
        require(stat.S_IMODE(protected(config).st_mode) == 0o600
                and read(config) == f"[client]\npassword={secret}\n".encode("ascii"), "INVALID_ADMISSION")
        args = [self.client, f"--defaults-file={config}", "--no-login-paths", "--protocol=TCP",
                f"--host={t['hostname']}", f"--port={t['port']}", f"--database={t['schema']}",
                f"--user={principal(self.migrator)[0]}", "--ssl-mode=VERIFY_IDENTITY", f"--ssl-ca={ca}",
                "--tls-version=TLSv1.2,TLSv1.3", "--skip-reconnect", "--local-infile=0",
                "--batch", "--skip-column-names", "--skip-system-command", "--connect-timeout=2"]
        identity_query = b"""SELECT JSON_ARRAY(CONNECTION_ID(),CURRENT_USER(),CAST(CURRENT_ROLE() AS CHAR CHARACTER SET utf8mb4),
            @@proxy_user,DATABASE(),@@server_uuid,
            @@port,@@datadir,@@version,@@session.sql_mode,@@session.binlog_format,@@session.sql_log_bin);\n"""
        query = identity_query + b"SHOW SESSION STATUS LIKE 'Ssl_cipher';\nssl_session_data_print\n" + identity_query
        raw = bounded_command(args, self.work, query, 32768, self.remaining, parent_bound=sys.platform == "linux")
        # MySQL exports its current TLS session. Transfer it in memory, never to
        # disk or logs. OpenSSL emits only the peer certificate in canonical DER.
        pem = re.search(rb"(?m)^-----BEGIN SSL SESSION PARAMETERS-----\r?\n"
                        rb"(?:[A-Za-z0-9+/=]+\r?\n)+-----END SSL SESSION PARAMETERS-----\r?\n", raw)
        require(pem is not None, "INVALID_TARGET")
        rows = (raw[:pem.start()] + raw[pem.end():]).strip().decode("utf-8").splitlines()
        require(len(rows) == 3 and rows[0] == rows[2], "INVALID_TARGET")
        identity = json.loads(mysql_unescape(rows[0]))
        require(type(identity) is list and len(identity) == 12 and type(identity[0]) is int and identity[0] > 0
                and identity[1:] == [self.migrator, "NONE", None, self.schema, t["serverUuid"],
                                                         int(t["port"]), t["datadir"], t["version"], t["sqlMode"],
                                                         "ROW", 1]
                and re.fullmatch(r"Ssl_cipher\t[A-Za-z0-9_-]+", rows[1]), "INVALID_TARGET")
        leaf = bounded_command([openssl, "sess_id", "-cert", "-outform", "DER"], self.work,
                               pem.group(), 16384, self.remaining, parent_bound=sys.platform == "linux")
        require(leaf.startswith(b"\x30") and sha(leaf) == expected_leaf, "TLS_PEER_MISMATCH")
        self.epoch()
        self.remaining()

    def issue(self, before, after, secret):
        require(re.fullmatch(r"[A-Za-z0-9_-]{43,128}", secret), "INVALID_ADMISSION")
        existing = self.direct_grants(locked=True)
        required = grants(self.schema, before, after)
        require(existing == grants(self.schema, before), "INVALID_GRANTS")
        # Deliver the generated secret to mysql on stdin. MySQL rewrites account passwords in its logs.
        name = account(self.migrator)
        self.raw(";\n".join([*grant_sql("GRANT", required - existing, self.migrator),
                             f"ALTER USER {name} IDENTIFIED BY '{secret}' ACCOUNT LOCK",
                             f"ALTER USER {name} DISCARD OLD PASSWORD"]))
        require(self.direct_grants(locked=True) == required, "INVALID_GRANTS")

    def activate(self):
        # Unlock alone can never restore a secret already rotated by containment.
        self.raw(f"ALTER USER {account(self.migrator)} ACCOUNT UNLOCK", schema=False)

    def lock(self):
        self.raw(f"ALTER USER {account(self.migrator)} ACCOUNT LOCK", schema=False)

    def retire_login(self):
        self.lock()
        name = account(self.migrator)
        self.raw(f"ALTER USER {name} IDENTIFIED BY RANDOM PASSWORD PASSWORD EXPIRE ACCOUNT LOCK;\n"
                 f"ALTER USER {name} DISCARD OLD PASSWORD", schema=False)

    def retired_state(self):
        user, host = principal(self.migrator)
        rows = self._metadata_rows(f"""SELECT JSON_ARRAY(Host, account_locked, ssl_type, plugin, password_expired,
          COALESCE(JSON_CONTAINS_PATH(User_attributes,'one','$.additional_password'),0),
          CAST(SHA2(authentication_string,256) AS CHAR CHARACTER SET utf8mb4))
          FROM mysql.user WHERE User='{user}'""")
        require(len(rows) == 1 and len(rows[0]) == 7 and rows[0][:4] == [host, "Y", "ANY", "caching_sha2_password"],
                "DBA_CONTAINMENT_PENDING")
        state = rows[0]
        return state[6] if state[4:6] == ["Y", 0] and is_digest(state[6]) else None

    def drain(self, expected_ids):
        self.lock()
        expected_ids = set(expected_ids)
        migrator_user = principal(self.migrator)[0]
        for session in self.sessions():
            cid, user, host, db, _ = session
            if user != migrator_user:
                continue
            require(type(cid) is int and cid > 0 and cid in expected_ids and db == self.schema
                    and re.fullmatch(re.escape(self.ingress) + r"(?::[0-9]{1,5})?", host),
                    "UNEXPECTED_SESSION")
            # Read the exact same identity again before KILL. The locked account and epoch prevent reconnect.
            current = [row[:4] for row in self.sessions() if row[0] == cid]
            if current:
                require(current == [session[:4]], "UNEXPECTED_SESSION")
                self.raw(f"KILL CONNECTION {cid}", schema=False)
        while any(session[1] == migrator_user for session in self.sessions()):
            time.sleep(min(0.1, self.remaining()))

    def revoke(self, before, after, settled, *, retired=False):
        existing = self.direct_grants(locked=True)
        retained = grants(self.schema, settled)
        allowed = grants(self.schema, before, after) | grants(self.schema, after) | retained
        require(existing <= allowed, "INVALID_GRANTS")
        if not retired:
            self.retire_login()
        if existing - retained:
            self.raw(";\n".join(grant_sql("REVOKE", existing - retained, self.migrator)))
        # MySQL can remove explicit column UPDATEs when it revokes table UPDATE.
        observed = self.direct_grants(locked=True)
        require(observed <= retained, "INVALID_GRANTS")
        if retained - observed:
            self.raw(";\n".join(grant_sql("GRANT", retained - observed, self.migrator)))
        require(self.direct_grants(locked=True) == retained, "INVALID_GRANTS")

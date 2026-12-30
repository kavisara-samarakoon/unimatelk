"""Run the opt-in MySQL suites in disposable containers on a trusted Docker host.

The PR workflow itself (including this script) controls the runner and Docker daemon.
Network isolation limits the test processes only. Never use a privileged or secret-bearing host.
"""
from collections import deque
from contextlib import contextmanager
import hashlib
import io
import os
from pathlib import Path
import re
import secrets
import signal
import subprocess
import sys
import tarfile
import time
import xml.etree.ElementTree as ET

JAVA = "eclipse-temurin:25-jdk-noble@sha256:4b8048a40721206a8880e8cd3a6a699fb3d94be4afb5c8ff587bbd8b303149a1"
MYSQL = "mysql:8.4.13@sha256:40cbe63f35f4ebcf8261d4bf3eceabce8a7d0043fef38b36315206a0c91a60ea"
PORT = 13307
SQL_MODE = "ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES,NO_ZERO_IN_DATE,NO_ZERO_DATE,ERROR_FOR_DIVISION_BY_ZERO,NO_ENGINE_SUBSTITUTION"


LABEL = "org.unimatelk.core-mysql"
GUARD = "com.unimatelk.integration.B02MySqlGuardTest"
GUARD_METHOD = "guardRejectsMissingOrUnsafeDatabaseConfigBeforeSpringContextRefresh"
BOOTSTRAP = {"pom.xml", "mvnw", ".mvn/wrapper/maven-wrapper.properties"}
MAVEN = ("./mvnw", "-B", "-ntp")


def diagnostic(output):
    # Allow only structural markers from the tail. Arbitrary exception messages, SQL,
    # XML, URLs, fixture values and command arguments must never reach the job log.
    tail = deque(maxlen=12)
    for line in output.splitlines():
        match = re.search(r"Tests run: \d+, Failures: \d+, Errors: \d+, Skipped: \d+"
                          r"|(?:Caused by: |Exception in thread \"main\" )[\w.]+(?:Exception|Error)"
                          r"|SQL State\s*:\s*[A-Z0-9]{5}|Error Code\s*:\s*\d{1,5}"
                          r"|(?:table is full|Communications link failure|Failed to obtain JDBC Connection"
                          r"|Unable to obtain connection|Failed to configure a DataSource|Unknown database"
                          r"|Failed to load driver class|Public Key Retrieval is not allowed|checksum mismatch"
                          r"|Unable to create native thread|Could not initialize class|Failed to bind properties"
                          r"|Unable to open JDBC Connection|Too many open files|read-only file system|No qualifying bean)"
                          r"|BUILD FAILURE|ERROR \d{4} \([A-Z0-9]{5}\)"
                          r"|(?:Compilation failure|Could not resolve dependencies|Could not transfer artifact"
                          r"|Connection refused|UnknownHostException|OutOfMemoryError|Access denied"
                          r"|No such container|No such file or directory|Cannot connect to the Docker daemon"
                          r"|Permission denied|No space left on device|timed out|port is already allocated)", line)
        if match and (not tail or tail[-1] != match.group()):
            tail.append(match.group())
    return " / ".join(tail) or "no safe diagnostic markers"


def command(*args, env=None, stdin=None, check=True, timeout=30):
    operation = " ".join(args[:2])
    try:
        result = subprocess.run(args, env={**os.environ, **(env or {})}, input=stdin,
                                capture_output=True, timeout=timeout)
    except subprocess.TimeoutExpired as exc:
        output = (exc.stdout or b"") + b"\n" + (exc.stderr or b"")
        raise RuntimeError(f"{operation} timed out after {timeout}s: {diagnostic(output.decode(errors='replace'))}") from None
    result.stdout = result.stdout.decode(errors="replace")
    result.stderr = result.stderr.decode(errors="replace")
    if check and result.returncode:
        details = diagnostic(result.stdout + "\n" + result.stderr)
        raise RuntimeError(f"{operation} exited {result.returncode}: {details}")
    return result


def docker(*args, **kwargs):
    return command("docker", *args, **kwargs)


@contextmanager
def managed(cleanup, *args):
    try:
        yield
    except BaseException:
        try:
            cleanup(*args)
        except BaseException as error:
            print(f"Secondary cleanup failure in {cleanup.__name__}: {error}", file=sys.stderr)
        raise
    else:
        cleanup(*args)


def remove_containers(label):
    containers = docker("ps", "-aq", "--filter", "label=" + label).stdout.split()
    if containers:
        docker("rm", "--force", "--volumes", *containers, timeout=45)
    if docker("ps", "-aq", "--filter", "label=" + label).stdout.strip():
        raise RuntimeError("Disposable containers remain")


def start(label, memory, *args, env=None):
    return docker("run", "-d", "--label", label, "--security-opt=no-new-privileges",
                  "--pids-limit=512", "--memory=" + memory, "--memory-swap=" + memory,
                  *args, env=env, timeout=240).stdout.strip()


def tracked_inputs():
    # Take names and modes from Git, including the accepted unstaged Java fixture edits.
    entries = command("git", "ls-files", "-sz", "--", *sorted(BOOTSTRAP), "src").stdout
    files = {}
    for entry in entries.rstrip("\0").split("\0"):
        meta, name = entry.split("\t", 1)
        mode, blob, stage = meta.split()
        path = Path(name)
        if (stage != "0" or mode not in {"100644", "100755"} or path.resolve() != Path.cwd() / path
                or not path.is_file() or not re.fullmatch(r"[\w./-]+", name)):
            raise ValueError("Invalid tracked input")
        if name == "src/test/js/chat-security.test.mjs":
            continue  # Standalone Node suite belongs to Application CI.
        if name not in BOOTSTRAP and not re.fullmatch(
                r"src/(?:(?:main|test)/java/[\w/]+\.java|main/resources/(?:META-INF/spring\.factories"
                r"|application(?:-prod|-local-migrate)?\.properties|db/(?:migration|upgrade)/V\w+\.sql"
                r"|static/[\w/-]+\.(?:js|css|html|svg)))", name):
            raise ValueError("Unexpected tracked input under src")
        data = path.read_bytes()
        if not name.endswith(".java") and hashlib.sha1(f"blob {len(data)}\0".encode() + data).hexdigest() != blob:
            raise ValueError("Modified build input or resource. Refusing to copy local configuration")
        files[name] = (int(mode, 8) & 0o777, data)
    if not BOOTSTRAP <= files.keys():
        raise ValueError("Missing tracked Maven input")
    return files


def copy_inputs(runner, directory, files):
    archive = io.BytesIO()
    expected = []
    with tarfile.open(fileobj=archive, mode="w") as tar:
        for name, (mode, data) in files.items():
            info = tarfile.TarInfo(name)
            # Maven can treat epoch-zero resources as already copied into an absent target.
            info.mtime = 1_700_000_000
            info.mode, info.size = mode, len(data)
            tar.addfile(info, io.BytesIO(data))
            expected.append(f"{hashlib.sha256(data).hexdigest()}  ./{name}")
    docker("exec", "-i", "-w", directory, runner, "tar", "-xf", "-", stdin=archive.getvalue())
    verify_files(runner, directory, expected)


def verify_files(runner, directory, expected):
    actual = docker("exec", "-w", directory, runner, "find", ".", "!", "-type", "d",
                    "(", "!", "-type", "f", "-print", "-o", "-exec", "sha256sum", "{}", "+", ")")
    if sorted(actual.stdout.splitlines()) != sorted(expected):
        raise RuntimeError(f"Unexpected file or digest in {directory}")
    print(f"Verified {len(expected)} tracked files in {directory}")


def prepare(runner, files):
    docker("exec", runner, "mkdir", "/deps")
    copy_inputs(runner, "/deps", {key: files[key] for key in BOOTSTRAP})
    # The POM has no explicit Surefire provider or JUnit launcher dependency.
    # Resolve the versions managed by Spring Boot 4.0.10 without any project source.
    get = "org.apache.maven.plugins:maven-dependency-plugin:3.10.0:get"
    docker("exec", "-w", "/deps", runner, *MAVEN, "-Dmaven.test.skip=true", "test",
           get, "-Dartifact=org.apache.maven.surefire:surefire-junit-platform:3.5.6", timeout=440)
    docker("exec", "-w", "/deps", runner, *MAVEN, get,
           "-Dartifact=org.junit.platform:junit-platform-launcher:6.0.3", timeout=100)
    docker("network", "disconnect", "bridge", runner)
    networks = docker("inspect", "--format", "{{json .NetworkSettings.Networks}}", runner)
    routes = docker("exec", runner, "cat", "/proc/net/route")
    if networks.stdout.strip() != "{}" or len(routes.stdout.splitlines()) != 1:
        raise RuntimeError("Test network is not isolated")
    print("Network disconnected. All tests will run offline.")
    copy_inputs(runner, "/work", files)


def sql(database, statement, check=True):
    return docker("exec", "-i", database, "sh", "-c",
                  'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql --no-defaults -uroot --protocol=socket -BN',
                  stdin=statement.encode(), check=check, timeout=10)


def wait_for_mysql(database):
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        if docker("inspect", "-f", "{{.State.Running}}", database).stdout.strip() != "true":
            logs = docker("logs", "--tail", "40", database, check=False)
            raise RuntimeError("MySQL exited during initialization: " + diagnostic(logs.stdout + logs.stderr))
        # The image also runs a temporary initialization server with networking disabled.
        result = sql(database, "SELECT @@bind_address, @@port, @@skip_networking, @@log_bin, @@time_zone, @@sql_mode", check=False)
        if result.returncode == 0:
            address, port, offline, binlog, zone, mode = result.stdout.strip().split("\t")
            if offline == "0":
                if (address, port, binlog, zone) != ("127.0.0.1", str(PORT), "0", "+00:00"):
                    raise RuntimeError("Unexpected MySQL listener, binary logging or timezone")
                if set(mode.split(",")) != set(SQL_MODE.split(",")):
                    raise RuntimeError("Unexpected MySQL SQL mode")
                if sql(database, "SELECT Host FROM mysql.user WHERE User='root'").stdout.splitlines() != ["localhost"]:
                    raise RuntimeError("Expected root@localhost only")
                print("MySQL ready on isolated loopback, strict SQL, UTC and localhost-only root")
                return
        time.sleep(1)
    raise RuntimeError("MySQL startup timed out")


def inventory():
    suites = {}
    for section in Path(__file__).with_suffix(".txt").read_text().strip().split("\n\n"):
        name, *methods = section.splitlines()
        if name in suites or not methods or len(set(methods)) != len(methods):
            raise ValueError("Invalid test inventory")
        suites[name] = methods
    if len(suites) != 7 or sum(map(len, suites.values())) != 43:
        raise ValueError("Expected exactly seven core suites and 43 methods")
    return suites


def verify_report(report, name, methods):
    root = ET.fromstring(report)
    cases = root.findall("testcase")
    if root.tag != "testsuite" or root.get("name") != name or any(case.get("classname") != name for case in cases):
        raise ValueError(f"{name}: unexpected Surefire class")
    if sorted(case.get("name") for case in cases) != sorted(methods) or root.get("tests") != str(len(methods)):
        raise ValueError(f"{name}: missing, duplicate or unexpected test methods")
    for case in cases:
        for outcome in ("failure", "error", "skipped"):
            if case.find(outcome) is not None:
                raise ValueError(f"{name}.{case.get('name')}: {outcome}")
    if any(root.get(key) != "0" for key in ("failures", "errors", "skipped")):
        raise ValueError(f"{name}: failed, errored or skipped tests")


def run_tests(runner, name, methods, env):
    print(f"Running {name} ({len(methods)} methods)")
    result = docker("exec", *(arg for key in env for arg in ("-e", key)), runner,
                    *MAVEN, "-o", f"-Dtest={name}", "test", env=env, check=False, timeout=180)
    output = result.stdout + "\n" + result.stderr
    if env.get("UNIMATELK_TEST_DB_PASSWORD") and env["UNIMATELK_TEST_DB_PASSWORD"] in output:
        raise RuntimeError(f"{name}: test output contained a fixture credential")
    report = docker("exec", runner, "cat", f"target/surefire-reports/TEST-{name}.xml", check=False)
    try:
        if report.returncode or not report.stdout.strip():
            raise ValueError("missing Surefire XML")
        verify_report(report.stdout, name, methods)
        if result.returncode:
            raise ValueError("Maven failure")
    except (ET.ParseError, KeyError, TypeError, ValueError) as exc:
        reason = str(exc) if type(exc) is ValueError else "invalid XML"
        details = diagnostic(output + "\n" + report.stdout)
        raise RuntimeError(f"{name}: {reason} (exit {result.returncode}): {details}") from None


def drop_fixture(database, schema, user):
    sql(database, f"DROP DATABASE IF EXISTS {schema}; DROP USER IF EXISTS '{user}'@'127.0.0.1';")
    remaining = sql(database, f"""SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='{schema}';
        SELECT COUNT(*) FROM mysql.user WHERE user='{user}';""")
    if remaining.stdout.splitlines() != ["0", "0"]:
        raise RuntimeError("Fixture cleanup incomplete")


def verify_history(history, migrations):
    expected = sorted(f"SQL\t{script}\t1" for script in migrations)
    if len(set(expected)) != 27 or len(expected) != 27 or sorted(history.splitlines()) != expected:
        raise RuntimeError("Expected exactly 27 successful SQL migrations and no other Flyway history")


def run_suite(runner, database, index, name, methods, migrations):
    started = time.monotonic()
    schema = f"unimatelk{index}disposable"
    user = f"fixture{index}"
    password = secrets.token_hex(24)
    with managed(drop_fixture, database, schema, user):
        sql(database, f"""
            CREATE DATABASE {schema} CHARACTER SET utf8mb4;
            CREATE USER '{user}'@'127.0.0.1' IDENTIFIED BY '{password}';
            GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES, TRIGGER
                ON {schema}.* TO '{user}'@'127.0.0.1';
        """)
        run_tests(runner, name, methods, {
            "UNIMATELK_DISPOSABLE_MYSQL_TEST": "true",
            "UNIMATELK_TEST_DB_URL": f"jdbc:mysql://127.0.0.1:{PORT}/{schema}",
            "UNIMATELK_TEST_DB_USERNAME": user,
            "UNIMATELK_TEST_DB_PASSWORD": password,
        })
        history = sql(database, f"SELECT type,script,success FROM {schema}.flyway_schema_history")
        verify_history(history.stdout, migrations)
    print(f"PASS {name}: {len(methods)} executed, 27 migrations, fixture removed, {time.monotonic() - started:.1f}s")


def main():
    suites = inventory()
    files = tracked_inputs()
    migrations = [Path(name).name for name in files if name.endswith(".sql")]
    run_id = os.getenv("CORE_MYSQL_RUN", secrets.token_hex(16))
    if not re.fullmatch(r"(?:[a-f0-9]{32}|gha-\d+-\d+)", run_id):
        raise ValueError("Invalid cleanup label")
    label = LABEL + "=" + run_id
    with managed(remove_containers, label):
        print("Preparing JDK and Maven dependencies")
        runner = start(label, "3g", "--workdir", "/work", JAVA, "sleep", "infinity")
        prepare(runner, files)
        run_tests(runner, GUARD, [GUARD_METHOD], {})
        print("PASS: one offline guard method verified")
        verify_files(runner, "/work/target/classes/db", [
            f"{hashlib.sha256(data).hexdigest()}  ./{path.removeprefix('src/main/resources/db/')}"
            for path, (_, data) in files.items() if path.endswith(".sql")
        ])
        database = start(label, "2g", "--network", "container:" + runner,
                         "--tmpfs", "/var/lib/mysql:rw,nosuid,nodev,size=1g",
                         "-e", "MYSQL_ROOT_PASSWORD", "-e", "MYSQL_ROOT_HOST=localhost", MYSQL,
                         "--bind-address=127.0.0.1", f"--port={PORT}", "--mysqlx=OFF", "--skip-log-bin",
                         "--skip-name-resolve", "--default-time-zone=+00:00", f"--sql-mode={SQL_MODE}",
                         env={"MYSQL_ROOT_PASSWORD": secrets.token_hex(24)})
        wait_for_mysql(database)
        for index, (name, methods) in enumerate(suites.items()):
            run_suite(runner, database, index, name, methods, migrations)
        for title, container in (("MySQL", database), ("Java", runner)):
            peak = docker("exec", container, "cat", "/sys/fs/cgroup/memory.peak", check=False)
            if peak.returncode == 0:
                print(f"{title} peak memory: {int(peak.stdout) // 1048576} MiB")
    print("PASS: 43 core methods plus 1 guard, zero skips, disposable containers removed")


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, signal.default_int_handler)
    main()

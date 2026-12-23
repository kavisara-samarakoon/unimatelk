"""Build the first-install kit off the database host with JDK 25."""
import hashlib
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipapp
from zipfile import ZipFile, ZIP_DEFLATED

HERE = Path(__file__).resolve().parent
LIBRARIES = (
    "flyway-core-11.14.1.jar",
    "flyway-mysql-11.14.1.jar",
    "mysql-connector-j-26.10.0.jar",
    "jackson-annotations-2.21.jar",
    "jackson-core-2.21.8.jar",
    "jackson-databind-2.21.8.jar",
    "jackson-datatype-jsr310-2.21.8.jar",
)
RUNTIME_SOURCES = (
    "f04-c3-runtime-grants.sql", "sec02b-audit-runtime-grant.sql",
    "sec02c-staff-runtime-grants.sql", "sec02d-notice-runtime-grants.sql",
    "sec02e-notification-runtime-grants.sql",
)


def main():
    sys.path.insert(0, str(HERE.parent / "release-admission"))
    from checkpoints import artifact as migration_bytes, CHECKPOINTS

    artifact, javac, output = map(lambda arg: Path(arg).resolve(), sys.argv[1:])
    scripts = migration_bytes(artifact)
    output.mkdir(mode=0o700)
    libs = output / "lib"
    libs.mkdir()
    shutil.copyfile(artifact, output / "release.jar")
    with ZipFile(artifact) as jar, tempfile.TemporaryDirectory() as temp:
        entries = jar.namelist()
        for library in LIBRARIES:
            member = "BOOT-INF/lib/" + library
            if entries.count(member) != 1:
                raise ValueError("Unexpected packaged dependency")
            (libs / library).write_bytes(jar.read(member))
        classes = Path(temp)
        subprocess.run([javac, "--release", "25", "-classpath", str(libs / "*"), "-d", classes,
                        HERE / "FirstInstall.java"], check=True)
        with ZipFile(output / "worker.jar", "x", ZIP_DEFLATED) as worker:
            for file in sorted(classes.glob("*.class")):
                worker.write(file, file.name)
            worker.writestr("db/", "")
            worker.writestr("db/migration/", "")
            for entry, sql in zip(CHECKPOINTS, scripts, strict=True):
                worker.writestr("db/migration/" + entry.script, sql)
    with tempfile.TemporaryDirectory() as temp:
        inputs = Path(temp)
        for name in ("launch.py", "checkpoints.py", "database.py", "operations.py"):
            shutil.copyfile(HERE.parent / "release-admission" / name, inputs / name)
        for name in ("first_install.py", "build.py"):
            shutil.copyfile(HERE / name, inputs / name)
        for name in RUNTIME_SOURCES:
            shutil.copyfile(HERE.parent / name, inputs / name)
        zipapp.create_archive(inputs, output / "first-install.pyz", main="first_install:main")
    for name in ("reference.json", "unimatelk-first-install.service"):
        shutil.copyfile(HERE / name, output / name)
    for file in sorted(output.rglob("*")):
        if file.is_file():
            with file.open("rb") as content:
                print(hashlib.file_digest(content, "sha256").hexdigest(), file.relative_to(output), sep="  ")


if __name__ == "__main__":
    main()

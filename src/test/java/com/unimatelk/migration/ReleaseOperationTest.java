package com.unimatelk.migration;

import com.sun.security.auth.module.UnixSystem;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.unimatelk.migration.ReleaseManifest.Rejected;
import static com.unimatelk.migration.ReleaseMigrationPolicyTest.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReleaseOperationTest {
    @TempDir Path temp;
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final UUID attempt = UUID.fromString(ATTEMPT);

    private byte[] admitted() {
        return """
                {"formatVersion":1,"state":"RESERVED","attemptId":"%s","generation":"1",
                 "approvalSha256":"%s","enrollmentSha256":"%s","artifactSha256":"%s","trustSha256":"%s",
                 "migrationsSha256":"%s","hostsSha256":"%s","launcherSha256":"%s",
                 "issuedAt":"2026-12-22T12:00:00Z","admittedAt":"2026-12-22T12:01:00Z","expiresAt":"2026-12-22T12:10:00Z",
                 "ownerAuthorization":"owner/1","independentReview":"review/1","phasePolicy":"fresh-bootstrap",
                 "checkpointVerification":"verified/1","targetReference":"target/1","targetEpoch":"epoch/1",
                 "admissionFence":"fence/1","launcherQualification":"launcher/1","recoveryPoint":"restore/1",
                 "previousClosure":"genesis","current":"empty","target":"1"}
                """.formatted(ATTEMPT, DIGEST, DIGEST, DIGEST, DIGEST, ReleaseManifest.MIGRATIONS_SHA256, DIGEST, DIGEST)
                .getBytes(UTF_8);
    }

    @Test
    void requiresAReservedAttemptAndIndependentCheckpointEvidence() {
        var approval = ReleaseManifest.read(replace(approval(DIGEST), "12:30:00Z", "12:10:00Z"));
        assertDoesNotThrow(() -> ReleaseOperation.verifyAdmission(admitted(), approval, DIGEST, DIGEST, clock));
        for (String state : List.of("OPEN", "CLOSED", "MUTATION_STARTED", "CLOSURE_PENDING")) {
            assertThrows(Rejected.class, () -> ReleaseOperation.verifyAdmission(
                    replace(admitted(), "RESERVED", state), approval, DIGEST, DIGEST, clock));
        }
        assertThrows(Rejected.class, () -> ReleaseOperation.verifyAdmission(new byte[0], approval, DIGEST, DIGEST, clock));
        assertThrows(Rejected.class, () -> ReleaseOperation.verifyAdmission(
                replace(admitted(), "\"generation\":\"1\"", "\"generation\":\"0\""), approval, DIGEST, DIGEST, clock));
        assertThrows(Rejected.class, () -> ReleaseOperation.verifyAdmission(
                replace(admitted(), "verified/1", ""), approval, DIGEST, DIGEST, clock));
        assertThrows(Rejected.class, () -> ReleaseOperation.verifyAdmission(
                replace(admitted(), "12:01:00Z", "12:06:00Z"), approval, DIGEST, DIGEST, clock));
        assertThrows(Rejected.class, () -> ReleaseOperation.verifyAdmission(admitted(), approval, "b".repeat(64), DIGEST, clock));
        assertThrows(Rejected.class, () -> ReleaseOperation.verifyAdmission(admitted(), approval, DIGEST, "b".repeat(64), clock));
        assertThrows(Rejected.class, () -> ReleaseOperation.verifyAdmission(
                replace(admitted(), ATTEMPT, UUID.randomUUID().toString()), approval, DIGEST, DIGEST, clock));
        assertThrows(IOException.class, () -> ReleaseOperation.protectedRecord(Path.of("/nonexistent-i01-operation.json")));
        assertThrows(Rejected.class, () -> ReleaseOperation.protectedRecord(temp.resolve("operation.json")));
    }

    // Retain the original advisory lock/marker regression as a filesystem comparison.
    // The release admission boundary is now owned by the supervisor.
    private static FileLock exclusiveLock(FileChannel channel) throws IOException {
        try {
            var lock = channel.tryLock();
            if (lock != null) {
                return lock;
            }
        } catch (OverlappingFileLockException ignored) {
        }
        throw new Rejected("Local lock held.");
    }

    @Test
    void refusesUnsafePrivateFilesAndLinkAliases() throws IOException {
        Path file = Files.createFile(temp.resolve("password"), PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rw-------")));
        long uid = new UnixSystem().getUid();
        ReleaseOperation.privatePath(file, uid, false);
        assertThrows(Rejected.class, () -> ReleaseOperation.privatePath(file, uid + 1, false));
        Path alias = Files.createLink(temp.resolve("hard"), file);
        assertThrows(Rejected.class, () -> ReleaseOperation.privatePath(file, uid, false));
        Files.delete(alias);
        Path link = Files.createSymbolicLink(temp.resolve("symbolic"), file);
        assertThrows(Rejected.class, () -> ReleaseOperation.privatePath(link, uid, false));
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        assertThrows(Rejected.class, () -> ReleaseOperation.privatePath(file, uid, false));
    }

    @Test
    void exclusiveLaunchLockRejectsASecondInvocationAndDoesNotProveClosure() throws IOException {
        Path file = Files.createFile(temp.resolve("launch.lock"));
        try (var first = FileChannel.open(file, WRITE);
             var second = FileChannel.open(file, WRITE)) {
            try (var lock = exclusiveLock(first)) {
                assertTrue(lock.isValid());
                assertThrows(Rejected.class, () -> exclusiveLock(second));
                ReleaseOperation.writeEvidence(temp, attempt, "MUTATION_STARTED", "synthetic mutation marker\n");
            }
            try (var lock = exclusiveLock(second)) {
                assertTrue(lock.isValid());
                assertThrows(IOException.class, () -> ReleaseOperation.writeEvidence(temp, attempt, "MUTATION_STARTED", "retry"));
            }
        }
        assertEquals("synthetic mutation marker\n", Files.readString(temp.resolve(attempt + ".MUTATION_STARTED")));
        assertFalse(Files.exists(temp.resolve(attempt + ".CLOSED")));
        assertFalse(Files.exists(temp.resolve(attempt + ".CLOSURE_PENDING")));
    }

    @Test
    void forcedProcessExitReleasesLockButRetainsMutationEvidence() throws Exception {
        Path lockFile = Files.createFile(temp.resolve("launch.lock"));
        Path started = temp.resolve(attempt + ".MUTATION_STARTED");
        Path ready = temp.resolve("ready");
        String classpath = Path.of(JournalFixture.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                + java.io.File.pathSeparator
                + Path.of(ReleaseOperation.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var command = new ProcessBuilder(java, "-cp", classpath, JournalFixture.class.getName(), temp.toString());
        command.environment().clear();
        var child = command.start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.exists(ready) && child.isAlive() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertTrue(Files.exists(ready), "The fixture must durably record mutation before it is killed.");
            try (var second = FileChannel.open(lockFile, WRITE)) {
                assertThrows(Rejected.class, () -> exclusiveLock(second));
            }
        } finally {
            child.destroyForcibly();
            assertTrue(child.waitFor(10, TimeUnit.SECONDS));
        }
        assertEquals("durable before simulated SQL\n", Files.readString(started));
        try (var second = FileChannel.open(lockFile, WRITE);
             var lock = exclusiveLock(second)) {
            assertTrue(lock.isValid());
            assertThrows(IOException.class, () -> ReleaseOperation.writeEvidence(temp, attempt, "MUTATION_STARTED", "retry"));
        }
        assertFalse(Files.exists(temp.resolve(attempt + ".CLOSURE_PENDING")));
    }

    public static final class JournalFixture {
        public static void main(String[] args) throws Exception {
            Path directory = Path.of(args[0]);
            try (var channel = FileChannel.open(directory.resolve("launch.lock"), WRITE);
                 var lock = exclusiveLock(channel)) {
                ReleaseOperation.writeEvidence(directory, UUID.fromString(ATTEMPT), "MUTATION_STARTED",
                        "durable before simulated SQL\n");
                Files.createFile(directory.resolve("ready"));
                System.in.read();
            }
        }
    }

    @Test
    void leavesExistingEvidenceUnmodifiedWhenExclusiveCreationFails() throws Exception {
        Path existing = Files.writeString(temp.resolve("previous"), "prior evidence");
        Files.createSymbolicLink(temp.resolve(attempt + ".MUTATION_STARTED"), existing);
        assertThrows(IOException.class,
                () -> ReleaseOperation.writeEvidence(temp, attempt, "MUTATION_STARTED", "overwrite"));
        assertEquals("prior evidence", Files.readString(existing));
        assertThrows(IOException.class,
                () -> ReleaseOperation.writeEvidence(temp.resolve("missing"), attempt, "MUTATION_STARTED", "fail"));
    }

    @Test
    void preDdlCallbackLocksThenRecordsAndStopsIfEvidenceCannotBeWritten() throws Exception {
        var target = mock(ReleaseMigrationTarget.class);
        var operation = mock(ReleaseOperation.class);
        var context = mock(Context.class);
        var migration = mock(MigrationInfo.class);
        var connection = mock(Connection.class);
        var statement = mock(Statement.class);
        var rows = mock(ResultSet.class);

        var version = MigrationVersion.fromVersion("1");
        when(context.getMigrationInfo()).thenReturn(migration);
        when(migration.getVersion()).thenReturn(version);
        when(context.getConnection()).thenReturn(connection);
        when(target.verify(connection)).thenReturn(102L);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(rows);
        doThrow(new IOException("synthetic input/output failure")).when(operation).beforeSql("1", 102L);

        var callback = new ReleaseMigrationRunner.BeforeMigration(target, operation, version, List.of());
        assertTrue(callback.supports(Event.BEFORE_EACH_MIGRATE, context));
        assertFalse(callback.supports(Event.BEFORE_MIGRATE, context));
        assertTrue(callback.canHandleInTransaction(Event.BEFORE_EACH_MIGRATE, context));
        assertThrows(Rejected.class, () -> callback.handle(Event.BEFORE_EACH_MIGRATE, context));
        assertFalse(callback.started);

        var ordering = inOrder(target, statement, operation);
        ordering.verify(target).verify(connection);
        ordering.verify(statement).executeQuery(argThat(sql -> sql.contains("ORDER BY installed_rank") && !sql.endsWith("FOR UPDATE")));
        ordering.verify(statement).executeQuery(argThat(sql -> sql.endsWith("ORDER BY installed_rank FOR UPDATE")));
        ordering.verify(operation).beforeSql("1", 102L);

        doNothing().when(operation).beforeSql("1", 102L);
        callback.handle(Event.BEFORE_EACH_MIGRATE, context);
        assertTrue(callback.started);
        assertThrows(Rejected.class, () -> callback.handle(Event.BEFORE_EACH_MIGRATE, context));
    }
}

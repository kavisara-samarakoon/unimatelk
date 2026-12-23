package com.unimatelk.migration;

import com.sun.security.auth.module.UnixSystem;
import jdk.net.ExtendedSocketOptions;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.unimatelk.migration.ReleaseManifest.*;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

final class ReleaseOperation {
    static final Path ROOT = Path.of("/var/lib/unimatelk-release");
    private static final String FIELDS = "state attemptId generation approvalSha256 enrollmentSha256 artifactSha256 "
            + "migrationsSha256 trustSha256 hostsSha256 launcherSha256 current target issuedAt admittedAt expiresAt "
            + "ownerAuthorization independentReview phasePolicy checkpointVerification targetReference targetEpoch "
            + "admissionFence launcherQualification recoveryPoint previousClosure";

    enum State { OPEN, MUTATION_STARTED, CLOSURE_PENDING }

    private final Supervisor supervisor;
    private final Path authority;
    private final Path attempt;
    private final Path evidence;
    private final Map<String, String> reservation;
    private final ArtifactIdentity artifact;
    private State state = State.OPEN;

    private ReleaseOperation(Supervisor supervisor, Path authority, Path attempt, Path evidence,
                             Map<String, String> reservation, ArtifactIdentity artifact) {
        this.supervisor = supervisor;
        this.authority = authority;
        this.attempt = attempt;
        this.evidence = evidence;
        this.reservation = reservation;
        this.artifact = artifact;
    }

    static ReleaseOperation open(Path root, Supervisor supervisor, ReleaseManifest approval, byte[] authorityBytes,
                                 byte[] approvalBytes, byte[] enrollment, String targetEpoch, Clock clock) throws IOException {
        long uid = runnerUid();
        Path attempt = root.resolve("attempts").resolve(approval.attemptId().toString());
        Path evidence = root.resolve("evidence");
        privatePath(evidence, uid, true);
        verifyBytes(authorityBytes, supervisor.authorityDigest, "AUTHORITY_MISMATCH");
        var reservation = verifyAdmission(authorityBytes, approval, sha256(approvalBytes), sha256(enrollment), clock);
        if (!targetEpoch.equals(reservation.get("targetEpoch"))) {
            throw reject("ADMISSION", "AUTHORITY_MISMATCH");
        }
        Path artifact = attempt.resolve("release.jar");
        var operation = new ReleaseOperation(supervisor, root.resolve("operation.json"), attempt, evidence, reservation,
                ArtifactIdentity.read(artifact));
        operation.verifyStillAdmitted();
        operation.record(State.OPEN.name(), "protected claim received");
        operation.verifyStillAdmitted();
        return operation;
    }

    static Map<String, String> verifyAdmission(byte[] record, ReleaseManifest approval, String approvalDigest,
                                                String enrollmentDigest, Clock clock) {
        var values = fields(record, FIELDS);
        var admitted = timestamp(values.get("admittedAt"));
        var issued = timestamp(values.get("issuedAt"));
        var expires = timestamp(values.get("expiresAt"));
        Instant now = clock.instant();
        if (!"RESERVED".equals(values.get("state")) || !values.get("generation").matches("[1-9][0-9]{0,17}")
                || !approval.attemptId().equals(uuid(values.get("attemptId")))
                || !approvalDigest.equals(digest(values.get("approvalSha256")))
                || !enrollmentDigest.equals(digest(values.get("enrollmentSha256")))
                || !approval.issuedAt().equals(issued) || !approval.expiresAt().equals(expires)
                || admitted.isBefore(issued) || admitted.isAfter(now) || !admitted.isBefore(expires)
                || Duration.between(admitted, expires).compareTo(Duration.ofMinutes(10)) > 0
                || !approval.current().equals(values.get("current")) || !approval.target().equals(values.get("target"))
                || !approval.artifactSha256().equals(values.get("artifactSha256"))
                || !approval.migrationsSha256().equals(values.get("migrationsSha256"))
                || !approval.trustSha256().equals(values.get("trustSha256"))
                || !approval.ownerAuthorization().equals(values.get("ownerAuthorization"))
                || !approval.independentReview().equals(values.get("independentReview"))
                || !approval.phasePolicy().equals(values.get("phasePolicy"))
                || !approval.targetReference().equals(values.get("targetReference"))
                || !approval.recoveryPoint().equals(values.get("recoveryPoint"))) {
            throw reject("ADMISSION", "INVALID_ADMISSION");
        }
        if (!now.isBefore(expires)) {
            throw reject("ADMISSION", "DEADLINE_EXPIRED");
        }
        for (String field : Set.of("checkpointVerification", "admissionFence", "launcherQualification", "targetEpoch")) {
            reference(values.get(field));
        }
        if (!"genesis".equals(values.get("previousClosure"))) {
            digest(values.get("previousClosure"));
        }
        digest(values.get("hostsSha256"));
        digest(values.get("launcherSha256"));
        return Map.copyOf(values);
    }

    void verifyStillAdmitted() {
        try {
            verifyBytes(protectedRecord(authority), supervisor.authorityDigest, "AUTHORITY_MISMATCH");
            verifyBytes(protectedRecord(attempt.resolve("approval.json")), reservation.get("approvalSha256"), "AUTHORITY_MISMATCH");
            verifyBytes(protectedRecord(attempt.resolve("target.json")), reservation.get("enrollmentSha256"), "AUTHORITY_MISMATCH");
            verifyBytes(protectedRecord(authority.resolveSibling("launcher.json")), reservation.get("launcherSha256"), "AUTHORITY_MISMATCH");
            verifyBytes(protectedRecord(attempt.resolve("hosts")), reservation.get("hostsSha256"), "ARTIFACT_OR_TRUST_MISMATCH");
            verifyBytes(trustBytes(attempt.resolve("trust.p12")), reservation.get("trustSha256"), "ARTIFACT_OR_TRUST_MISMATCH");
            if (!artifact.equals(ArtifactIdentity.read(attempt.resolve("release.jar")))) {
                throw reject("ADMISSION", "ARTIFACT_OR_TRUST_MISMATCH");
            }
        } catch (IOException failure) {
            throw reject("ADMISSION", "AUTHORITY_MISMATCH");
        }
        // The supervisor checks its original wall/monotonic budget after the potentially blocking reads.
        supervisor.check();
    }

    static void verifyBytes(byte[] raw, String expected, String reason) {
        if (!expected.equals(sha256(raw))) {
            throw reject("ADMISSION", reason);
        }
    }

    void startMutation() throws IOException {
        verifyStillAdmitted();
        if (state != State.OPEN) {
            throw reject("MIGRATE", "INVALID_ADMISSION");
        }
        record(State.MUTATION_STARTED.name(), "Flyway may mutate schema or history after this record");
        state = State.MUTATION_STARTED;
        verifyStillAdmitted();
    }

    void beforeSql(String version, long connectionId) throws IOException {
        verifyStillAdmitted();
        if (state != State.MUTATION_STARTED || !version.matches("[0-9]+(?:\\.[0-9]+)*") || connectionId <= 0) {
            throw reject("PRE_DDL", "INVALID_ADMISSION");
        }
        record("starting-" + version, "connectionId=" + connectionId);
        verifyStillAdmitted();
    }

    void closurePending() throws IOException {
        verifyStillAdmitted();
        record(State.CLOSURE_PENDING.name(), "runner checks completed, DBA closure required");
        state = State.CLOSURE_PENDING;
        verifyStillAdmitted();
    }

    private void record(String event, String detail) throws IOException {
        try {
            UUID attemptId = uuid(reservation.get("attemptId"));
            writeEvidence(evidence, attemptId, event, "attemptId=" + attemptId
                    + "\nauthoritySha256=" + supervisor.authorityDigest + "\nclaimId=" + supervisor.claimId
                    + "\ngeneration=" + reservation.get("generation") + "\ntargetEpoch=" + reservation.get("targetEpoch")
                    + "\nat=" + Instant.now() + "\n" + detail + "\n");
        } catch (IOException failure) {
            throw reject("EVIDENCE", "DURABLE_EVIDENCE_FAILURE");
        }
    }

    static void writeEvidence(Path directory, UUID attempt, String event, String detail) throws IOException {
        var path = directory.resolve(attempt + "." + event);
        var permissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"));
        try (var file = FileChannel.open(path, Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS), permissions)) {
            ByteBuffer bytes = UTF_8.encode(detail);
            while (bytes.hasRemaining()) {
                file.write(bytes);
            }
            file.force(true);
        }
        try (var parent = FileChannel.open(directory, READ, NOFOLLOW_LINKS)) {
            parent.force(true);
        }
    }

    static byte[] trustBytes(Path path) throws IOException {
        protectedFile(path);
        try (var input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            byte[] trust = input.readNBytes(65537);
            if (trust.length > 65536) {
                throw reject("ADMISSION", "ARTIFACT_OR_TRUST_MISMATCH");
            }
            return trust;
        }
    }

    static byte[] protectedRecord(Path path) throws IOException {
        protectedFile(path);
        try (var input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            return input.readNBytes(MAX_RECORD_BYTES + 1);
        }
    }

    static void protectedDirectory(Path path) throws IOException {
        if (!path.isAbsolute() || !path.equals(path.normalize())) {
            throw new Rejected("Invalid protected release path.");
        }
        Path checked = path.getRoot();
        checkProtected(checked, true);
        for (Path part : path) {
            checked = checked.resolve(part);
            checkProtected(checked, true);
        }
    }

    static void protectedFile(Path path) throws IOException {
        protectedDirectory(path.getParent());
        checkProtected(path, false);
    }

    private static void checkProtected(Path path, boolean directory) throws IOException {
        var attrs = Files.readAttributes(path, "unix:uid,mode,nlink,isDirectory,isRegularFile", NOFOLLOW_LINKS);
        if (!(Boolean) attrs.get(directory ? "isDirectory" : "isRegularFile") || (int) attrs.get("uid") != 0
                || ((int) attrs.get("mode") & 0022) != 0 || Files.isWritable(path)
                || (!directory && (int) attrs.get("nlink") != 1)) {
            throw new Rejected("Release authority requires protected root-owned paths.");
        }
    }

    static void privatePath(Path path, long uid, boolean directory) throws IOException {
        var attrs = Files.readAttributes(path, "unix:uid,mode,nlink,isDirectory,isRegularFile", NOFOLLOW_LINKS);
        if (!(Boolean) attrs.get(directory ? "isDirectory" : "isRegularFile") || (int) attrs.get("uid") != uid
                || ((int) attrs.get("mode") & 07777) != (directory ? 0700 : 0600)
                || (!directory && (int) attrs.get("nlink") != 1)) {
            throw new Rejected("Release execution paths must be private to the dedicated runner.");
        }
    }

    static long runnerUid() {
        long uid = new UnixSystem().getUid();
        if (uid == 0) {
            throw new Rejected("Use a dedicated unprivileged release runner identity.");
        }
        return uid;
    }

    private record ArtifactIdentity(Object key, Instant modified, long size) {
        static ArtifactIdentity read(Path path) throws IOException {
            protectedFile(path);
            var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (attrs.fileKey() == null) {
                throw reject("ADMISSION", "ARTIFACT_OR_TRUST_MISMATCH");
            }
            return new ArtifactIdentity(attrs.fileKey(), attrs.lastModifiedTime().toInstant(), attrs.size());
        }
    }

    static final class Supervisor implements AutoCloseable {
        private final SocketChannel channel;
        private final DataInputStream input;
        private final String authorityDigest;
        private final UUID claimId;
        private byte[] password;

        private Supervisor(SocketChannel channel) throws IOException {
            this.channel = channel;
            this.input = new DataInputStream(Channels.newInputStream(channel));
            check('I');
            authorityDigest = digest(new String(input.readNBytes(64), US_ASCII));
            claimId = uuid(new String(input.readNBytes(36), US_ASCII));
            int length = input.readInt();
            if (length <= 0 || length > 4096) {
                throw reject("ADMISSION", "INVALID_ADMISSION");
            }
            password = new byte[length];
            try {
                input.readFully(password);
            } catch (IOException failure) {
                Arrays.fill(password, (byte) 0);
                throw failure;
            }
        }

        static Supervisor connect(Path root) {
            if (!"Linux".equals(System.getProperty("os.name")) || !"amd64".equals(System.getProperty("os.arch"))) {
                throw reject("LAUNCH", "PROTECTED_CONTEXT_MISSING");
            }
            try {
                protectedDirectory(root);
                var channel = SocketChannel.open(StandardProtocolFamily.UNIX);
                try {
                    channel.connect(UnixDomainSocketAddress.of(root.resolve("supervisor.sock")));
                    var peer = channel.getOption(ExtendedSocketOptions.SO_PEERCRED);
                    if (!"root".equals(peer.user().getName())) {
                        throw reject("LAUNCH", "PROTECTED_CONTEXT_MISSING");
                    }
                    return new Supervisor(channel);
                } catch (IOException | RuntimeException failure) {
                    channel.close();
                    throw failure;
                }
            } catch (IOException | UnsupportedOperationException failure) {
                throw reject("LAUNCH", "PROTECTED_CONTEXT_MISSING");
            }
        }

        byte[] takePassword() {
            byte[] value = password;
            password = null;
            return value;
        }

        void check() {
            check('C');
        }

        private void check(char request) {
            try {
                var message = ByteBuffer.wrap(new byte[] {(byte) request});
                while (message.hasRemaining()) {
                    channel.write(message);
                }
                switch (input.read()) {
                    case 'O' -> { }
                    case 'E' -> throw reject("ADMISSION", "DEADLINE_EXPIRED");
                    case 'A' -> throw reject("ADMISSION", "AUTHORITY_MISMATCH");
                    default -> throw reject("LAUNCH", "PROTECTED_CONTEXT_MISSING");
                }
            } catch (IOException failure) {
                throw reject("LAUNCH", "PROTECTED_CONTEXT_MISSING");
            }
        }

        @Override
        public void close() throws IOException {
            if (password != null) {
                Arrays.fill(password, (byte) 0);
            }
            channel.close();
        }
    }
}

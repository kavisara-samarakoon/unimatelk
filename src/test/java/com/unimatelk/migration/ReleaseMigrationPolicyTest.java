package com.unimatelk.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.CoreMigrationType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static com.unimatelk.migration.ReleaseManifest.Rejected;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReleaseMigrationPolicyTest {
    static final String ATTEMPT = "9ab9e466-c2bd-4cdd-a887-0408ee45f946";
    static final String DIGEST = "a".repeat(64);
    static final Instant NOW = Instant.parse("2026-12-22T12:05:00Z");
    @TempDir Path temp;

    static byte[] approval(String artifactSha256) {
        return """
                {"formatVersion":1,"attemptId":"%s","ownerAuthorization":"owner/1","independentReview":"review/1",
                 "issuedAt":"2026-12-22T12:00:00Z","expiresAt":"2026-12-22T12:30:00Z",
                 "environment":"staging","targetReference":"target/1","schema":"uni_release",
                 "principal":"release_migrator@localhost","artifactSha256":"%s","migrationsSha256":"%s","trustSha256":"%s",
                 "current":"empty","target":"1","phasePolicy":"fresh-bootstrap","recoveryPoint":"restore/1"}
                """.formatted(ATTEMPT, artifactSha256, ReleaseManifest.MIGRATIONS_SHA256, DIGEST).getBytes(UTF_8);
    }

    static byte[] enrollment() {
        return """
                {"formatVersion":1,"environment":"staging","targetReference":"target/1","endpoint":"192.0.2.8",
                 "hostname":"mysql.staging.example","port":"3306","schema":"uni_release","principal":"release_migrator@localhost",
                 "serverUuid":"b7993f8e-c61f-4445-9a2c-27339f681827","version":"8.4.13","distribution":"MySQL Community Server - GPL",
                 "compileOs":"Linux","architecture":"x86_64","sqlMode":"STRICT_TRANS_TABLES","datadir":"/srv/mysql/",
                 "trustSha256":"%s","checkpoint":"empty","targetEpoch":"epoch/1","hostEvidence":"hosts/1","storageEvidence":"volumes/1"}
                """.formatted(DIGEST).getBytes(UTF_8);
    }

    @Test
    void acceptsAConsistentRecordAndInvocation() {
        var manifest = ReleaseManifest.read(approval(DIGEST));
        var invocation = ReleaseMigrationRunner.Invocation.parse(new String[]{"--target", "1", "--current", "empty",
                "--attempt", ATTEMPT});
        assertDoesNotThrow(() -> manifest.verifyInvocation(invocation.attempt(), invocation.current(), invocation.target(), NOW));
        assertThrows(Rejected.class, () -> manifest.verifyInvocation(UUID.randomUUID(), "empty", "1", NOW));
        assertThrows(Rejected.class, () -> manifest.verifyInvocation(invocation.attempt(), "1", "1", NOW));
        assertThrows(Rejected.class, () -> manifest.verifyInvocation(invocation.attempt(), "empty", "2", NOW));
        assertThrows(Rejected.class, () -> manifest.verifyInvocation(invocation.attempt(), "empty", "1", manifest.expiresAt()));
        assertThrows(Rejected.class, () -> manifest.verifyInvocation(invocation.attempt(), "empty", "1", manifest.issuedAt().minusSeconds(1)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"formatVersion\":1,\"formatVersion\":1", "\"formatVersion\":\"1\"", "\"formatVersion\":1.0",
            "\"formatVersion\":2", "\"formatVersion\":1,\"unknown\":\"value\"",
            "\"formatVersion\":1,\"attemptId\":\"9ab9e466-c2bd-4cdd-a887-0408ee45f946\"",
            "\"formatVersion\":1,\"issuedAt\":\"2026-12-22T12:00:00Z\""})
    void rejectsAmbiguousOrUnknownJsonFields(String replacement) {
        assertThrows(Rejected.class, () -> ReleaseManifest.read(replace(approval(DIGEST), "\"formatVersion\":1", replacement)));
    }

    @Test
    void rejectsMalformedApprovalAndCheckpoints() {
        assertThrows(Rejected.class, () -> ReleaseManifest.read(new byte[]{(byte) 0xC3, 0x28}));
        assertThrows(Rejected.class, () -> ReleaseManifest.read(new byte[0]));
        assertThrows(Rejected.class, () -> ReleaseManifest.read(replace(approval(DIGEST), "12:30:00Z", "11:30:00Z")));
        assertThrows(Rejected.class, () -> ReleaseManifest.read(replace(approval(DIGEST), "\"target\":\"1\"", "\"target\":\"latest\"")));
        assertThrows(Rejected.class, () -> ReleaseManifest.read(replace(approval(DIGEST), "\"current\":\"empty\"", "\"current\":\"2\"")));
        assertThrows(Rejected.class, () -> ReleaseManifest.read(replace(approval(DIGEST), ReleaseManifest.MIGRATIONS_SHA256, DIGEST)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"mysql.staging.example|mysql.staging.example?sslMode=DISABLED",
            "192.0.2.8|192.0.2.008", "192.0.2.8|192.0.2.8,192.0.2.9", "3306|65536",
            "uni_release|uni_wrong", "release_migrator@localhost|release_migrator@%",
            "release_migrator@localhost|root@localhost", "staging.example|staging.example@wrong.example",
            "8.4.13|8.4.12", "x86_64|aarch64", "MySQL Community Server - GPL|MariaDB", "volumes/1|", "empty|1"})
    void rejectsUnboundOrMalformedTarget(String delta) {
        String[] pair = delta.split("\\|", -1);
        var manifest = ReleaseManifest.read(approval(DIGEST));
        assertThrows(Rejected.class, () -> ReleaseMigrationTarget.read(replace(enrollment(), pair[0], pair[1]), manifest));
    }

    @Test
    void pinsHostMappingAndTlsPropertiesAndRefusesAlternateTrust() throws Exception {
        var target = ReleaseMigrationTarget.read(enrollment(), ReleaseManifest.read(approval(DIGEST)));
        assertEquals("jdbc:mysql://mysql.staging.example:3306/uni_release", target.jdbcUrl());
        target.verifyHostMapping("192.0.2.8 mysql.staging.example\n".getBytes(UTF_8));
        assertThrows(Rejected.class, () -> target.verifyHostMapping("192.0.2.9 mysql.staging.example\n".getBytes(UTF_8)));
        target.verifyAddresses(new InetAddress[]{InetAddress.getByAddress(new byte[]{(byte) 192, 0, 2, 8})});
        assertThrows(java.io.IOException.class, () -> target.verifyAddresses(new InetAddress[]{InetAddress.getLoopbackAddress()}));
        var p = target.connectorProperties(temp.resolve("trust.p12"));
        assertEquals("VERIFY_IDENTITY", p.getProperty("sslMode"));
        assertEquals("false", p.getProperty("fallbackToSystemTrustStore"));
        assertEquals("false", p.getProperty("fallbackToSystemKeyStore"));
        assertEquals("false", p.getProperty("autoReconnect"));
        assertEquals("false", p.getProperty("autoReconnectForPools"));
        assertFalse(p.containsKey("password"));
        assertThrows(Rejected.class, () -> target.verifyTrustStore(new byte[]{1, 2, 3}));
    }

    @Test
    void verifiesEverySqlIdentityAndLoggingPredicate() throws Exception {
        var target = ReleaseMigrationTarget.read(enrollment(), ReleaseManifest.read(approval(DIGEST)));
        var connection = mock(Connection.class);
        var statement = mock(Statement.class);
        var identity = mock(ResultSet.class);
        var tls = mock(ResultSet.class);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(startsWith("SELECT DATABASE()"))).thenReturn(identity);
        when(statement.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'")).thenReturn(tls);
        when(tls.next()).thenReturn(true);
        when(tls.getString(2)).thenReturn("TLS_AES_256_GCM_SHA384");
        when(identity.next()).thenReturn(true);
        when(identity.getInt("port")).thenReturn(3306);
        when(identity.getLong("connection_id")).thenReturn(42L);
        var columns = Map.ofEntries(Map.entry("db", target.schema()), Map.entry("principal", target.principal()),
                Map.entry("roles", "NONE"), Map.entry("server_uuid", target.serverUuid().toString()),
                Map.entry("version", target.version()), Map.entry("distribution", target.distribution()),
                Map.entry("compile_os", target.compileOs()), Map.entry("architecture", target.architecture()),
                Map.entry("datadir", target.datadir()), Map.entry("global_mode", target.sqlMode()),
                Map.entry("session_mode", target.sqlMode()), Map.entry("table_names", "0"), Map.entry("log_bin", "1"),
                Map.entry("sql_log_bin", "1"), Map.entry("global_format", "ROW"), Map.entry("session_format", "ROW"),
                Map.entry("trust_creators", "0"));
        columns.forEach((key, value) -> runStub(identity, key, value));
        assertEquals(42L, target.verify(connection));
        for (var column : columns.entrySet()) {
            when(identity.getString(column.getKey())).thenReturn("unexpected");
            assertThrows(Rejected.class, () -> target.verify(connection), column.getKey());
            when(identity.getString(column.getKey())).thenReturn(column.getValue());
        }
        when(identity.getString("proxy_user")).thenReturn("proxy@localhost");
        assertThrows(Rejected.class, () -> target.verify(connection));
        when(identity.getString("proxy_user")).thenReturn(null);
        when(tls.getString(2)).thenReturn("");
        assertThrows(Rejected.class, () -> target.verify(connection));
    }

    private static void runStub(ResultSet row, String key, String value) {
        try {
            when(row.getString(key)).thenReturn(value);
        } catch (java.sql.SQLException failure) {
            throw new AssertionError(failure);
        }
    }

    @Test
    void requiresFlywayResolvedInventoryAndExplicitResolvedChecksums() {
        var flyway = mock(Flyway.class);
        var service = mock(MigrationInfoService.class);
        var migration = mock(MigrationInfo.class);
        var version = MigrationVersion.fromVersion("1");
        var scripts = List.of("V1__init.sql");
        when(flyway.info()).thenReturn(service);
        when(service.all()).thenReturn(new MigrationInfo[]{migration});
        when(migration.getScript()).thenReturn("V1__unexpected.sql");
        assertThrows(MigrationTarget.Rejected.class, () -> MigrationHistory.readHistory(flyway, version, scripts));

        when(migration.getScript()).thenReturn(scripts.getFirst());
        when(migration.getType()).thenReturn(CoreMigrationType.SQL);
        when(migration.getVersion()).thenReturn(version);
        when(migration.getState()).thenReturn(MigrationState.SUCCESS);
        when(migration.getInstalledRank()).thenReturn(1);
        when(migration.isChecksumMatching()).thenReturn(true);
        when(migration.getAppliedChecksum()).thenReturn(123);
        assertThrows(MigrationTarget.Rejected.class, () -> MigrationHistory.readHistory(flyway, version, scripts));
        when(migration.getResolvedChecksum()).thenReturn(123);
        assertEquals(version, MigrationHistory.readHistory(flyway, version, scripts).current());
    }

    @Test
    void verifiesArtifactAndEmbeddedMigrationsIndependently() throws Exception {
        Path resources = Path.of("src/main/resources");
        Path artifact = temp.resolve("candidate.jar");
        artificialJar(resources, artifact, false);
        var manifest = ReleaseManifest.read(approval(ReleaseManifest.sha256(Files.readAllBytes(artifact))));
        try (var loader = new URLClassLoader(new java.net.URL[]{resources.toUri().toURL()}, null)) {
            assertEquals(27, ReleaseManifest.inventory(artifact, loader).size());
            manifest.verifyArtifact(artifact, loader);
            assertThrows(Rejected.class, () -> ReleaseManifest.read(approval(DIGEST)).verifyArtifact(artifact, loader));
            artificialJar(resources, artifact, true);
            assertThrows(Rejected.class, () -> ReleaseManifest.inventory(artifact, loader));
        }
    }

    private static void artificialJar(Path resources, Path jar, boolean corrupt) throws Exception {
        try (var zip = new JarOutputStream(Files.newOutputStream(jar));
             var files = Files.walk(resources.resolve("db")).filter(Files::isRegularFile)) {
            for (Path file : files.toList()) {
                zip.putNextEntry(new JarEntry("BOOT-INF/classes/" + resources.relativize(file)));
                Files.copy(file, zip);
                if (corrupt && file.getFileName().toString().startsWith("V20261227_05__")) {
                    zip.write(' ');
                }
                zip.closeEntry();
            }
        }
    }

    @Test
    void rejectsOverridesAndDoesNotEchoSecretArguments() {
        assertThrows(Rejected.class, () -> ReleaseMigrationRunner.verifyOverrides(Map.of("FLYWAY_URL", "unsafe"), Set.of(), List.of()));
        assertThrows(Rejected.class, () -> ReleaseMigrationRunner.verifyOverrides(Map.of(), Set.of("loader.path"), List.of()));
        assertThrows(Rejected.class, () -> ReleaseMigrationRunner.verifyOverrides(Map.of(), Set.of("javax.net.ssl.trustStore"), List.of()));
        assertThrows(Rejected.class, () -> ReleaseMigrationRunner.verifyOverrides(Map.of(), Set.of(), List.of("-javaagent:agent.jar")));
        var output = new ByteArrayOutputStream();
        try (var stream = new PrintStream(output)) {
            assertEquals(1, ReleaseMigrationRunner.run(new String[]{"--password", "private-secret"}, stream, stream));
            assertEquals(0, ReleaseMigrationRunner.run(new String[]{"--help"}, stream, stream));
        }
        assertFalse(output.toString().contains("private-secret"));
    }

    static byte[] replace(byte[] raw, String original, String replacement) {
        return new String(raw, UTF_8).replace(original, replacement).getBytes(UTF_8);
    }
}

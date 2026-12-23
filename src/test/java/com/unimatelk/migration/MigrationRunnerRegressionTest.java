package com.unimatelk.migration;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MigrationRunnerRegressionTest {
    @Test
    void preservesLocalHelpExclusionAndPreStartMarkerCleanup() throws Exception {
        Path fixture = Files.createTempDirectory(Path.of("/tmp"), "unimatelk-i01-local-marker-");
        Path datadir = Files.createDirectory(fixture.resolve("data"));
        Path uuidFile = datadir.resolve("auto.cnf");
        UUID server = UUID.randomUUID();
        Files.writeString(uuidFile, "[auto]\nserver-uuid=" + server + "\n");
        String schema = "localmarker";
        Path marker = fixture.resolve(".flyway-" + server + "-" + schema + ".in-progress");
        String[] args = {"--jdbc-url", "jdbc:mysql://127.0.0.1:44881/" + schema, "--schema", schema,
                "--account", "localmigrator@127.0.0.1", "--datadir", datadir.toString(), "--server-uuid", server.toString(),
                "--password-file", fixture.resolve("missing-password").toString(), "--current", "empty", "--target", "1"};
        var diagnostics = new ByteArrayOutputStream();
        try (var output = new PrintStream(diagnostics)) {
            assertEquals(0, MigrationRunner.run(new String[]{"--help"}, output, output));
            assertTrue(diagnostics.toString().contains("disposable loopback"));
            Files.writeString(marker, "previous attempt");
            assertEquals(1, MigrationRunner.run(args, output, output));
            assertTrue(diagnostics.toString().contains("unfinished migration attempt"));
            assertEquals("previous attempt", Files.readString(marker));
            Files.delete(marker);
            assertEquals(1, MigrationRunner.run(args, output, output));
            assertTrue(diagnostics.toString().contains("regular password file"));
            assertFalse(Files.exists(marker));
        } finally {
            Files.deleteIfExists(marker);
            Files.delete(uuidFile);
            Files.delete(datadir);
            Files.delete(fixture);
        }
    }
}

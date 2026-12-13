package com.unimatelk.migration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirFactory;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class MigrationTargetTest {
    private static final UUID SERVER = UUID.fromString("0b613788-efa0-4824-a075-e38f40e8e2e0");
    @TempDir(factory = DisposableDirectory.class) Path directory;

    static class DisposableDirectory implements TempDirFactory {
        @Override
        public Path createTempDirectory(AnnotatedElementContext element, ExtensionContext context) throws java.io.IOException {
            return Files.createTempDirectory(Path.of("/tmp"), "unimatelk-c1-guard-");
        }
    }

    @Test
    void acceptsOnlyTheExplicitLocalSchemaAndDatadir() throws Exception {
        String[] args = args();
        var target = MigrationTarget.parse(args);
        assertEquals(directory.resolve("data").toRealPath(), target.datadir());
        assertEquals("unimatelk_disposable", target.schema());
        assertEquals("migration_operator@127.0.0.1", target.account());
        assertEquals(SERVER, target.serverUuid());

        args[3] = "wrong_schema";
        assertThrows(MigrationTarget.Rejected.class, () -> MigrationTarget.parse(args));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "jdbc:mysql://192.0.2.10:44881/unimatelk_disposable",
            "jdbc:mysql://127.0.0.1:3306/unimatelk_disposable",
            "jdbc:mysql://127.0.0.1:44881/unimatelk_disposable?user=ambient",
            "jdbc:mysql://127.0.0.1:44881,192.0.2.10:44881/unimatelk_disposable"
    })
    void rejectsNonDisposableUrlsBeforeOpeningAConnection(String url) throws Exception {
        String[] args = args();
        args[1] = url;
        assertThrows(MigrationTarget.Rejected.class, () -> MigrationTarget.parse(args));
    }

    @Test
    void rejectsAnUnverifiedDatadirUuidAndAnExposedPasswordFile() throws Exception {
        String[] args = args();
        String uuid = args[9];
        args[9] = UUID.randomUUID().toString();
        assertThrows(MigrationTarget.Rejected.class, () -> MigrationTarget.parse(args));
        args[9] = uuid;
        Files.setPosixFilePermissions(Path.of(args[11]), PosixFilePermissions.fromString("rw-r--r--"));
        assertThrows(MigrationTarget.Rejected.class, () -> MigrationTarget.parse(args).dataSource(id -> {}));
    }

    @Test
    void invalidInputIsNotEchoedInTheExitDiagnostic() throws Exception {
        String[] args = args();
        String sensitive = UUID.randomUUID().toString();
        args[1] += "?password=" + sensitive;
        var errors = new ByteArrayOutputStream();
        int exit = MigrationRunner.run(args, new PrintStream(new ByteArrayOutputStream()), new PrintStream(errors));
        assertEquals(1, exit);
        assertTrue(errors.toString().contains("127.0.0.1 endpoint"));
        assertFalse(errors.toString().contains(sensitive));
    }

    @ParameterizedTest
    @CsvSource({
            "version, 8.4.12", "db, other", "port, 44882", "datadir, /somewhere/other",
            "server_uuid, 2bb9d6a0-53e1-4e06-ad62-f08a731192b6", "principal, migration_operator@%",
            "log_bin, 0", "trust_creators, 1", "global_format, MIXED", "session_format, STATEMENT"
    })
    void rejectsIncorrectConnectedIdentityAndBinaryLogSettings(String column, String value) throws Exception {
        var target = MigrationTarget.parse(args());
        var connection = mock(Connection.class);
        var statement = mock(Statement.class);
        var row = mock(ResultSet.class);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(row);
        when(row.next()).thenReturn(true);
        when(row.getString("version")).thenReturn("8.4.13");
        when(row.getString("db")).thenReturn(target.schema());
        when(row.getString("principal")).thenReturn(target.account());
        when(row.getInt("port")).thenReturn(target.port());
        when(row.getString("datadir")).thenReturn(target.datadir() + "/");
        when(row.getString("server_uuid")).thenReturn(target.serverUuid().toString());
        when(row.getInt("log_bin")).thenReturn(1);
        when(row.getInt("trust_creators")).thenReturn(0);
        when(row.getString("global_format")).thenReturn("ROW");
        when(row.getString("session_format")).thenReturn("ROW");
        when(row.getLong("connection_id")).thenReturn(42L);
        assertEquals(42L, target.verify(connection));
        if (column.equals("port") || column.equals("log_bin") || column.equals("trust_creators")) {
            when(row.getInt(column)).thenReturn(Integer.parseInt(value));
        } else {
            when(row.getString(column)).thenReturn(value);
        }
        assertThrows(MigrationTarget.Rejected.class, () -> target.verify(connection));
    }

    private String[] args() throws Exception {
        Files.setPosixFilePermissions(directory, PosixFilePermissions.fromString("rwx------"));
        Path data = Files.createDirectory(directory.resolve("data"));
        Files.writeString(data.resolve("auto.cnf"), "[auto]\nserver-uuid=" + SERVER + "\n");
        Path secretFile = Files.createFile(directory.resolve("password"),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(secretFile, UUID.randomUUID().toString());
        return new String[]{"--jdbc-url", "jdbc:mysql://127.0.0.1:44881/unimatelk_disposable",
                "--schema", "unimatelk_disposable", "--account", "migration_operator@127.0.0.1",
                "--datadir", data.toString(), "--server-uuid", SERVER.toString(),
                "--password-file", secretFile.toString(), "--current", "empty", "--target", "20261211.01"};
    }
}


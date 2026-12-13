package com.unimatelk.migration;

import org.flywaydb.core.api.MigrationVersion;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

record MigrationTarget(String url, int port, String schema, String account, Path datadir,
                       UUID serverUuid, Path passwordFile, MigrationVersion current, MigrationVersion target) {
    static final String MYSQL_VERSION = "8.4.13";
    private static final Pattern URL = Pattern.compile("jdbc:mysql://127\\.0\\.0\\.1:([1-9][0-9]{0,4})/([a-zA-Z0-9_]{1,64})");
    private static final Pattern ACCOUNT = Pattern.compile("([a-zA-Z0-9_]{1,32})@127\\.0\\.0\\.1");
    private static final Set<String> OPTIONS = Set.of("--jdbc-url", "--schema", "--account", "--datadir",
            "--server-uuid", "--password-file", "--current", "--target");

    static MigrationTarget parse(String[] args) throws IOException {
        var options = new HashMap<String, String>();
        for (int i = 0; i < args.length; i += 2) {
            if (i + 1 == args.length || !OPTIONS.contains(args[i]) || options.putIfAbsent(args[i], args[i + 1]) != null) {
                throw new Rejected("Specify each supported option exactly once. See --help.");
            }
        }
        if (!options.keySet().equals(OPTIONS)) {
            throw new Rejected("All migration options are required. See --help.");
        }

        String url = options.get("--jdbc-url");
        var jdbc = URL.matcher(url);
        if (!jdbc.matches()) {
            throw new Rejected("The JDBC URL must name one 127.0.0.1 endpoint and schema, without URL options or credentials.");
        }
        int port = Integer.parseInt(jdbc.group(1));
        String schema = options.get("--schema");
        if (port > 65535 || port == 3306 || !jdbc.group(2).equals(schema)
                || Set.of("mysql", "sys", "information_schema", "performance_schema").contains(schema.toLowerCase(java.util.Locale.ROOT))) {
            throw new Rejected("The schema must match the JDBC URL on a dedicated non-default MySQL port.");
        }
        String account = options.get("--account");
        var principal = ACCOUNT.matcher(account);
        if (!principal.matches() || principal.group(1).equalsIgnoreCase("root")) {
            throw new Rejected("Specify the dedicated non-root migration account as user@127.0.0.1.");
        }

        Path datadir = verifyLocalDatadir(Path.of(options.get("--datadir")));
        UUID uuid = parseUuid(options.get("--server-uuid"));
        String localUuid = Files.readAllLines(datadir.resolve("auto.cnf")).stream()
                .filter(line -> line.startsWith("server-uuid=")).map(line -> line.substring("server-uuid=".length()))
                .findFirst().orElseThrow(() -> new Rejected("The disposable datadir has no server UUID."));
        if (!uuid.equals(parseUuid(localUuid))) {
            throw new Rejected("The supplied server UUID differs from the disposable datadir.");
        }
        String current = options.get("--current");
        Path password = Path.of(options.get("--password-file"));
        return new MigrationTarget(url, port, schema, account, datadir, uuid, password,
                "empty".equals(current) ? null : version(current), version(options.get("--target")));
    }

    private static Path verifyLocalDatadir(Path path) throws IOException {
        Path real = path.toRealPath();
        Path parent = real.getParent();
        Path temp = Path.of("/tmp").toRealPath();
        if (parent == null || parent.equals(temp) || !parent.startsWith(temp) || !Files.isDirectory(real)
                || !Files.isDirectory(parent) || !privateToOwner(parent) || !Files.getOwner(real).equals(Files.getOwner(parent))) {
            throw new Rejected("Use a MySQL datadir inside a private, task-owned temporary directory.");
        }
        return real;
    }

    private static UUID parseUuid(String text) {
        try {
            UUID uuid = UUID.fromString(text);
            if (uuid.toString().equalsIgnoreCase(text)) {
                return uuid;
            }
        } catch (IllegalArgumentException ignored) {
            // Do not include command-line input in diagnostics.
        }
        throw new Rejected("The disposable server UUID is invalid.");
    }

    private static MigrationVersion version(String text) {
        if (!text.matches("[0-9]+(?:\\.[0-9]+)*")) {
            throw new Rejected("Use a numeric Flyway version, or empty for the initial checkpoint.");
        }
        return MigrationVersion.fromVersion(text);
    }

    private static boolean privateToOwner(Path path) throws IOException {
        Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
        return Files.getOwner(path).getName().equals(System.getProperty("user.name"))
                && permissions.stream().allMatch(permission -> permission.name().startsWith("OWNER_"));
    }

    DataSource dataSource(LongConsumer connectionAudit) throws IOException {
        if (Files.isSymbolicLink(passwordFile) || !Files.isRegularFile(passwordFile) || !privateToOwner(passwordFile)) {
            throw new Rejected("Use a regular password file readable only by its owner.");
        }
        String password;
        try (var contents = Files.newInputStream(passwordFile, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            password = new String(contents.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        password = password.replaceFirst("\\r?\\n\\z", "");
        if (password.isEmpty() || password.indexOf('\n') >= 0 || password.indexOf('\r') >= 0) {
            throw new Rejected("The password file must contain one nonempty line.");
        }
        var dataSource = new DriverManagerDataSource() {
            @Override
            protected Connection getConnectionFromDriver(Properties properties) throws SQLException {
                Connection connection = super.getConnectionFromDriver(properties);
                try {
                    connectionAudit.accept(verify(connection));
                    return connection;
                } catch (SQLException | RuntimeException verificationFailure) {
                    try {
                        connection.close();
                    } catch (SQLException closeFailure) {
                        verificationFailure.addSuppressed(closeFailure);
                    }
                    throw verificationFailure;
                }
            }
        };
        dataSource.setUrl(url + "?sslMode=REQUIRED&connectTimeout=5000");
        dataSource.setUsername(account.substring(0, account.indexOf('@')));
        dataSource.setPassword(password);
        return dataSource;
    }

    long verify(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var row = statement.executeQuery("""
                     SELECT @@version AS version, DATABASE() AS db, CURRENT_USER() AS principal,
                            @@port AS port, @@datadir AS datadir, @@server_uuid AS server_uuid,
                            @@global.log_bin AS log_bin, @@global.binlog_format AS global_format,
                            @@session.binlog_format AS session_format,
                            @@global.log_bin_trust_function_creators AS trust_creators,
                            CONNECTION_ID() AS connection_id
                     """)) {
            if (!row.next() || !MYSQL_VERSION.equals(row.getString("version"))) {
                throw new Rejected("The connection did not report the qualified MySQL server version " + MYSQL_VERSION + ".");
            }
            if (!schema.equals(row.getString("db")) || port != row.getInt("port")
                    || !datadir.equals(Path.of(row.getString("datadir")).normalize())
                    || !serverUuid.toString().equalsIgnoreCase(row.getString("server_uuid"))) {
                throw new Rejected("The connected schema, port, datadir or server UUID differs from the disposable target.");
            }
            if (!account.equals(row.getString("principal"))) {
                throw new Rejected("CURRENT_USER() does not match the explicit migration account.");
            }
            if (row.getInt("log_bin") != 1 || row.getInt("trust_creators") != 0
                    || !"ROW".equals(row.getString("global_format")) || !"ROW".equals(row.getString("session_format"))) {
                throw new Rejected("Expected binary logging enabled, ROW global and session formats, and log_bin_trust_function_creators=OFF.");
            }
            return row.getLong("connection_id");
        }
    }

    Path attemptFile() {
        return datadir.getParent().resolve(".flyway-" + serverUuid + "-" + schema + ".in-progress");
    }

    static final class Rejected extends RuntimeException {
        Rejected(String message) {
            super(message);
        }
    }
}


import com.mysql.cj.Constants;
import com.mysql.cj.jdbc.Driver;
import com.mysql.cj.jdbc.JdbcConnection;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.BaseCallback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;

import javax.net.ssl.SSLSocket;
import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.HashMap;

/** Fixed, one-phase Flyway worker. The protected DBA service supplies all inputs on stdin. */
public final class FirstInstall {
    public static void main(String[] args) {
        try {
            if (args.length != 0) throw new IllegalStateException();
            var input = new BufferedReader(new InputStreamReader(System.in, java.nio.charset.StandardCharsets.UTF_8));
            String[] request = input.readLine().split("\t", -1);
            String password = input.readLine();
            if (request.length != 17 || password == null || !password.matches("[A-Za-z0-9_-]{64}")
                    || input.readLine() != null || Runtime.version().feature() != 25
                    || !"26.10.0".equals(Constants.CJ_VERSION)) throw new IllegalStateException();
            try (var version = Flyway.class.getResourceAsStream("/org/flywaydb/core/internal/version.txt")) {
                if (version == null || !"11.14.1".equals(new String(version.readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8).strip())) throw new IllegalStateException();
            }
            run(request, password);
        } catch (Exception | LinkageError failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && sql.getErrorCode() != 0) {
                    String state = sql.getSQLState();
                    System.out.printf("FIRST_INSTALL SQL error=%d state=%s%n", sql.getErrorCode(),
                            state != null && state.matches("[A-Z0-9]{5}") ? state : "unknown");
                    break;
                }
            }
            System.out.println("FIRST_INSTALL WORKER_REFUSED");
            System.exit(1);
        }
    }

    private static void run(String[] r, String password) throws Exception {
        record Target(String hostname, String endpoint, String port, String schema, String principal,
                      String uuid, String datadir, String distribution, String os, String arch,
                      String mode, String caseMode, String leaf, String trust, String version) {}
        var t = new Target(r[0], r[1], r[2], r[3], r[4], r[5], r[6], r[7], r[8], r[9],
                r[10], r[11], r[12], r[13], r[14]);
        int count = Integer.parseInt(r[15]);
        int before = Integer.parseInt(r[16]);
        var store = KeyStore.getInstance("PKCS12");
        try (var trust = Files.newInputStream(Path.of(t.trust()))) {
            store.load(trust, "changeit".toCharArray());
        }
        if (store.size() != 1) throw new IllegalStateException();
        String alias = store.aliases().nextElement();
        if (!store.isCertificateEntry(alias) || !(store.getCertificate(alias) instanceof X509Certificate ca)
                || ca.getBasicConstraints() < 0) throw new IllegalStateException();

        var properties = new HashMap<String, String>();
        properties.put("user", t.principal().split("@", -1)[0]);
        properties.put("password", password);
        properties.put("sslMode", "VERIFY_IDENTITY");
        properties.put("tlsVersions", "TLSv1.2,TLSv1.3");
        properties.put("trustCertificateKeyStoreUrl", Path.of(t.trust()).toUri().toASCIIString());
        properties.put("trustCertificateKeyStoreType", "PKCS12");
        properties.put("trustCertificateKeyStorePassword", "changeit");
        properties.put("fallbackToSystemTrustStore", "false");
        properties.put("fallbackToSystemKeyStore", "false");
        properties.put("autoReconnect", "false");
        properties.put("allowPublicKeyRetrieval", "false");
        properties.put("allowLoadLocalInfile", "false");
        properties.put("allowMultiQueries", "false");
        properties.put("paranoid", "true");
        properties.put("logger", "com.mysql.cj.log.NullLogger");
        properties.put("connectTimeout", "3000");
        properties.put("socketTimeout", "15000");
        properties.put("connectionCollation", "utf8mb4_0900_ai_ci");

        DataSource source = new org.flywaydb.core.internal.jdbc.DriverDataSource(
                FirstInstall.class.getClassLoader(), Driver.class.getName(),
                "jdbc:mysql://" + t.hostname() + ":" + t.port() + "/" + t.schema(),
                properties.get("user"), password, properties) {
            @Override public Connection getConnection() throws SQLException {
                Connection connection = super.getConnection();
                try {
                    var jdbc = connection.unwrap(JdbcConnection.class);
                    var socket = (SSLSocket) ((com.mysql.cj.NativeSession) jdbc.getSession()).getProtocol().getSocketConnection().getMysqlSocket();
                    var remote = (InetSocketAddress) socket.getRemoteSocketAddress();
                    var peer = socket.getSession().getPeerCertificates()[0];
                    String leaf = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(peer.getEncoded()));
                    if (!t.endpoint().equals(remote.getAddress().getHostAddress()) || !t.leaf().equals(leaf)) {
                        throw new SQLException("Peer identity mismatch");
                    }
                    try (var statement = connection.createStatement(); var row = statement.executeQuery("""
                        SELECT DATABASE(), CURRENT_USER(), CURRENT_ROLE(), COALESCE(@@proxy_user,''),
                               @@port, @@server_uuid, @@datadir, @@version, @@version_comment,
                               @@version_compile_os, @@version_compile_machine, @@global.sql_mode, @@session.sql_mode,
                               @@lower_case_table_names, @@global.log_bin, @@session.sql_log_bin,
                               @@global.binlog_format, @@session.binlog_format, @@log_bin_trust_function_creators,
                               @@require_secure_transport, @@global.time_zone, @@default_storage_engine
                        """)) {
                        var expected = List.of(t.schema(), t.principal(), "NONE", "", t.port(), t.uuid(),
                                t.datadir(), "8.4.13", t.distribution(), t.os(), t.arch(), t.mode(), t.mode(),
                                t.caseMode(), "1", "1", "ROW", "ROW", "0", "1", "+00:00", "InnoDB");
                        if (!row.next()) throw new SQLException("Missing identity");
                        for (int i = 0; i < expected.size(); i++) {
                            if (!expected.get(i).equals(row.getString(i + 1))) throw new SQLException("Target identity mismatch");
                        }
                    }
                    try (var statement = connection.createStatement()) {
                        statement.execute("SET SESSION time_zone='+00:00', lock_wait_timeout=5, innodb_lock_wait_timeout=5");
                    }
                    return connection;
                } catch (Exception failure) {
                    connection.close();
                    throw new SQLException("JDBC target refused", failure);
                }
            }

            @Override public Connection getConnection(String user, String secret) throws SQLException {
                throw new SQLException("Credential overrides are disabled");
            }
        };

        var flyway = Flyway.configure().dataSource(source).locations("classpath:db/migration")
                .schemas(t.schema()).defaultSchema(t.schema()).table("flyway_schema_history")
                .target(t.version()).createSchemas(false).baselineOnMigrate(false).cleanDisabled(true)
                .outOfOrder(false).group(false).mixed(false).placeholderReplacement(false)
                .skipDefaultCallbacks(true).validateMigrationNaming(true).validateOnMigrate(true)
                .ignoreMigrationPatterns("versioned:pending").connectRetries(0).lockRetryCount(0)
                .loggers(QuietLog.class.getName()).callbacks(new BaseCallback() {
                    @Override public boolean supports(Event event, Context context) {
                        return event == Event.BEFORE_EACH_MIGRATE;
                    }
                    @Override public void handle(Event event, Context context) {
                        try (var statement = context.getConnection().createStatement();
                             var rows = statement.executeQuery(
                                     "SELECT installed_rank FROM flyway_schema_history ORDER BY installed_rank FOR UPDATE")) {
                            while (rows.next()) {
                                // Confirm the pinned adapter can take its history-row lock before DDL.
                            }
                        } catch (SQLException failure) {
                            throw new org.flywaydb.core.api.FlywayException("History lock refused", failure);
                        }
                        System.out.println("START " + context.getMigrationInfo().getVersion());
                    }
                }).load();
        var initial = flyway.info();
        if (initial.applied().length != before || initial.pending().length != count
                || !flyway.validateWithResult().validationSuccessful) throw new IllegalStateException();
        if (count > 0) {
            var result = flyway.migrate();
            if (!result.success || result.migrationsExecuted != count) throw new IllegalStateException();
        }
        var finalInfo = flyway.info();
        if (finalInfo.pending().length != 0 || finalInfo.applied().length != before + count
                || !flyway.validateWithResult().validationSuccessful) throw new IllegalStateException();
        System.out.println("DONE " + count);
    }

    public static final class QuietLog implements org.flywaydb.core.api.logging.LogCreator, org.flywaydb.core.api.logging.Log {
        @Override public org.flywaydb.core.api.logging.Log createLogger(Class<?> type) { return this; }
        @Override public boolean isDebugEnabled() { return false; }
        @Override public void debug(String message) {}
        @Override public void info(String message) {}
        @Override public void warn(String message) {}
        @Override public void error(String message) {}
        @Override public void error(String message, Exception failure) {}
        @Override public void notice(String message) {}
    }
}

package com.unimatelk.migration;

import org.springframework.jdbc.datasource.AbstractDataSource;

import javax.sql.DataSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

import static com.unimatelk.migration.ReleaseManifest.*;
import static java.nio.charset.StandardCharsets.UTF_8;

record ReleaseMigrationTarget(String environment, String targetReference, String endpoint, String hostname, int port,
                              String schema, String principal, UUID serverUuid, String version, String distribution,
                              String compileOs, String architecture, String sqlMode, String datadir, String trustSha256,
                              String checkpoint, String targetEpoch, String hostEvidence, String storageEvidence) {
    // Integrity password for a store of public CA certificates.
    private static final String TRUST_STORE_PASSWORD = "changeit";
    private static final String DNS_LABEL = "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?";
    private static final String DNS_NAME = "(?=.*[a-z])" + DNS_LABEL + "(?:\\." + DNS_LABEL + ")+";
    private static final String OCTET = "(?:0|[1-9][0-9]?|1[0-9]{2}|2[0-4][0-9]|25[0-5])";
    private static final String IPV4 = OCTET + "(?:\\." + OCTET + "){3}";

    static ReleaseMigrationTarget read(byte[] enrollment, ReleaseManifest approval) {
        var f = fields(enrollment, "environment targetReference endpoint hostname port schema principal serverUuid "
                + "version distribution compileOs architecture sqlMode datadir trustSha256 checkpoint targetEpoch hostEvidence storageEvidence");
        String port = f.get("port");
        String datadir = f.get("datadir");
        if (!port.matches("[1-9][0-9]{0,4}") || Integer.parseInt(port) > 65535 || !f.get("endpoint").matches(IPV4)
                || f.get("hostname").length() > 253 || !f.get("hostname").matches(DNS_NAME)
                || !datadir.matches("/[a-zA-Z0-9_./-]*/") || !Path.of(datadir).normalize().equals(Path.of(datadir))
                || datadir.contains("//") || !f.get("sqlMode").matches("[A-Z0-9_]+(?:,[A-Z0-9_]+)*")) {
            throw reject("TARGET", "INVALID_TARGET");
        }
        validateSchemaAndPrincipal(f.get("schema"), f.get("principal"));
        var target = new ReleaseMigrationTarget(reference(f.get("environment")), reference(f.get("targetReference")),
                f.get("endpoint"), f.get("hostname"), Integer.parseInt(port), f.get("schema"), f.get("principal"),
                uuid(f.get("serverUuid")), f.get("version"), f.get("distribution"), f.get("compileOs"), f.get("architecture"),
                f.get("sqlMode"), datadir, digest(f.get("trustSha256")), f.get("checkpoint"),
                reference(f.get("targetEpoch")), reference(f.get("hostEvidence")), reference(f.get("storageEvidence")));
        if (!"8.4.13".equals(target.version) || !"MySQL Community Server - GPL".equals(target.distribution)
                || !"Linux".equals(target.compileOs) || !"x86_64".equals(target.architecture)
                || !target.environment.equals(approval.environment()) || !target.targetReference.equals(approval.targetReference())
                || !target.schema.equals(approval.schema()) || !target.principal.equals(approval.principal())
                || !target.trustSha256.equals(approval.trustSha256()) || !target.checkpoint.equals(approval.current())) {
            throw reject("TARGET", "INVALID_TARGET");
        }
        return target;
    }

    static void validateSchemaAndPrincipal(String schema, String principal) {
        String[] account = principal.split("@", -1);
        if (!schema.matches("[a-zA-Z0-9_]{1,64}")
                || Set.of("mysql", "sys", "information_schema", "performance_schema").contains(schema.toLowerCase(Locale.ROOT))
                || account.length != 2 || !account[0].matches("[a-zA-Z0-9_]{1,32}") || account[0].equalsIgnoreCase("root")
                || !(account[1].equals("localhost") || account[1].matches(IPV4) || account[1].matches(DNS_NAME))) {
            throw reject("TARGET", "INVALID_TARGET");
        }
    }

    void verifyTrustStore(byte[] bytes) throws IOException, GeneralSecurityException {
        if (!trustSha256.equals(sha256(bytes))) {
            throw reject("TARGET", "INVALID_TARGET");
        }
        var store = KeyStore.getInstance("PKCS12");
        store.load(new ByteArrayInputStream(bytes), TRUST_STORE_PASSWORD.toCharArray());
        var aliases = store.aliases();
        if (!aliases.hasMoreElements()) {
            throw reject("TARGET", "INVALID_TARGET");
        }
        while (aliases.hasMoreElements()) {
            var alias = aliases.nextElement();
            if (!store.isCertificateEntry(alias) || !(store.getCertificate(alias) instanceof X509Certificate certificate)
                    || certificate.getBasicConstraints() < 0) {
                throw reject("TARGET", "INVALID_TARGET");
            }
        }
    }

    String jdbcUrl() {
        return "jdbc:mysql://" + hostname + ":" + port + "/" + schema;
    }

    Properties connectorProperties(Path trustStore) {
        var p = new Properties();
        p.setProperty("user", principal.substring(0, principal.indexOf('@')));
        p.setProperty("sslMode", "VERIFY_IDENTITY");
        p.setProperty("tlsVersions", "TLSv1.2,TLSv1.3");
        p.setProperty("trustCertificateKeyStoreUrl", trustStore.toUri().toASCIIString());
        p.setProperty("trustCertificateKeyStoreType", "PKCS12");
        p.setProperty("trustCertificateKeyStorePassword", TRUST_STORE_PASSWORD);
        p.setProperty("fallbackToSystemTrustStore", "false");
        p.setProperty("fallbackToSystemKeyStore", "false");
        p.setProperty("autoReconnect", "false");
        p.setProperty("autoReconnectForPools", "false");
        p.setProperty("allowPublicKeyRetrieval", "false");
        p.setProperty("allowLoadLocalInfile", "false");
        p.setProperty("allowMultiQueries", "false");
        p.setProperty("paranoid", "true");
        p.setProperty("logger", "com.mysql.cj.log.NullLogger");
        p.setProperty("connectTimeout", "5000");
        return p;
    }

    DataSource dataSource(Path trustStore, byte[] bytes, ReleaseOperation operation) throws IOException {
        String password;
        try {
            password = UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().replaceFirst("\\r?\\n\\z", "");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
        if (password.isEmpty() || password.chars().anyMatch(Character::isISOControl)) {
            throw new Rejected("Invalid migration password file.");
        }
        var properties = connectorProperties(trustStore);
        properties.setProperty("password", password);
        return new AbstractDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                var driver = DriverManager.getDriver(jdbcUrl());
                if (!driver.getClass().getName().equals("com.mysql.cj.jdbc.Driver")) {
                    throw new SQLException("The packaged Connector/J driver is required.");
                }
                operation.verifyStillAdmitted();
                Connection connection;
                try {
                    connection = driver.connect(jdbcUrl(), properties);
                } catch (SQLException failure) {
                    throw reject("TARGET", "INVALID_TARGET");
                }
                if (connection == null) {
                    throw reject("TARGET", "INVALID_TARGET");
                }
                return admitConnection(connection, operation);
            }


            @Override
            public Connection getConnection(String user, String password) throws SQLException {
                throw new SQLException("Release credential overrides are disabled.");
            }
        };
    }

    Connection admitConnection(Connection connection, ReleaseOperation operation) throws SQLException {
        try {
            operation.verifyStillAdmitted();
            verify(connection);
            operation.verifyStillAdmitted();
            return connection;
        } catch (SQLException | RuntimeException rejected) {
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                rejected.addSuppressed(closeFailure);
            }
            throw rejected;
        }
    }

    long verify(Connection connection) throws SQLException {
        long id;
        try (var query = connection.createStatement();
             var row = query.executeQuery("""
                     SELECT DATABASE() AS db, CURRENT_USER() AS principal, CURRENT_ROLE() AS roles,
                            @@session.proxy_user AS proxy_user, @@port AS port, @@server_uuid AS server_uuid,
                            @@version AS version, @@version_comment AS distribution, @@version_compile_os AS compile_os,
                            @@version_compile_machine AS architecture, @@datadir AS datadir,
                            @@global.sql_mode AS global_mode, @@session.sql_mode AS session_mode,
                            @@global.lower_case_table_names AS table_names, @@global.log_bin AS log_bin,
                            @@session.sql_log_bin AS sql_log_bin, @@global.binlog_format AS global_format,
                            @@session.binlog_format AS session_format,
                            @@global.log_bin_trust_function_creators AS trust_creators, CONNECTION_ID() AS connection_id
                     """)) {
            if (!row.next() || !schema.equals(row.getString("db")) || !principal.equals(row.getString("principal"))
                    || !"NONE".equals(row.getString("roles")) || row.getString("proxy_user") != null
                    || port != row.getInt("port") || !serverUuid.toString().equals(row.getString("server_uuid"))) {
                throw reject("TARGET", "INVALID_TARGET");
            }
            if (!version.equals(row.getString("version")) || !distribution.equals(row.getString("distribution"))
                    || !compileOs.equals(row.getString("compile_os")) || !architecture.equals(row.getString("architecture"))
                    || !datadir.equals(row.getString("datadir")) || !sqlMode.equals(row.getString("global_mode"))
                    || !sqlMode.equals(row.getString("session_mode")) || !"0".equals(row.getString("table_names"))) {
                throw reject("TARGET", "INVALID_TARGET");
            }
            if (!"1".equals(row.getString("log_bin")) || !"1".equals(row.getString("sql_log_bin"))
                    || !"ROW".equals(row.getString("global_format")) || !"ROW".equals(row.getString("session_format"))
                    || !"0".equals(row.getString("trust_creators"))) {
                throw reject("TARGET", "INVALID_TARGET");
            }
            id = row.getLong("connection_id");
        }
        try (var query = connection.createStatement();
             var row = query.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'")) {
            if (id <= 0 || !row.next() || row.getString(2) == null || row.getString(2).isBlank()) {
                throw reject("TARGET", "INVALID_TARGET");
            }
        }
        return id;
    }

    void verifyHostMapping(byte[] bytes) {
        if (!Arrays.equals(bytes, (endpoint + " " + hostname + "\n").getBytes(UTF_8))) {
            throw reject("TARGET", "INVALID_TARGET");
        }
    }

    void verifyResolution() throws IOException {
        verifyAddresses(InetAddress.getAllByName(hostname));
    }

    void verifyAddresses(InetAddress[] addresses) throws IOException {
        if (addresses.length == 0 || Arrays.stream(addresses).anyMatch(address -> !endpoint.equals(address.getHostAddress()))) {
            throw new IOException("Release DNS does not resolve exclusively to its enrolled address.");
        }
    }
}

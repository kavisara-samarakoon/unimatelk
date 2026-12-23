package com.unimatelk.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.output.ValidateResult;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.unimatelk.migration.MigrationRunner.label;
import static com.unimatelk.migration.MigrationTarget.Rejected;

final class MigrationHistory {
    static final String LOCATION = "classpath:db/migration";
    static final String TABLE = "flyway_schema_history";

    private MigrationHistory() {
    }

    static void verifyFlywayVersion() throws IOException {
        try (var version = Flyway.class.getResourceAsStream("/org/flywaydb/core/internal/version.txt")) {
            if (version == null || !MigrationRunner.FLYWAY_VERSION.equals(new String(version.readAllBytes(), StandardCharsets.UTF_8).strip())) {
                throw new Rejected("The packaged Flyway version must be " + MigrationRunner.FLYWAY_VERSION + ".");
            }
        }
    }

    static History readHistory(Flyway flyway, MigrationVersion target) {
        return readHistory(flyway, target, List.of());
    }

    static History readHistory(Flyway flyway, MigrationVersion target, List<String> approvedScripts) {
        List<MigrationInfo> migrations = Arrays.stream(flyway.info().all()).sorted().toList();
        if (!approvedScripts.isEmpty() && !migrations.stream().map(MigrationInfo::getScript).toList().equals(approvedScripts)) {
            throw new Rejected("Flyway resolved a migration inventory different from the approved artifact.");
        }
        var applied = new ArrayList<Applied>();
        var pending = new ArrayList<MigrationVersion>();
        boolean unapplied = false;
        boolean knownTarget = false;
        for (MigrationInfo migration : migrations) {
            MigrationVersion version = migration.getVersion();
            if (version == null || !migration.getType().name().equals("SQL")) {
                throw new Rejected("Migration history contains an unexpected non-versioned SQL entry or a baseline.");
            }
            knownTarget |= version.equals(target);
            MigrationState state = migration.getState();
            if (state == MigrationState.SUCCESS && !unapplied && version.compareTo(target) <= 0
                    && Integer.valueOf(applied.size() + 1).equals(migration.getInstalledRank())
                    && migration.getAppliedChecksum() != null && migration.isChecksumMatching()
                    && (approvedScripts.isEmpty() || migration.getAppliedChecksum().equals(migration.getResolvedChecksum()))) {
                applied.add(new Applied(version, migration.getInstalledRank(), migration.getAppliedChecksum(),
                        migration.getScript(), migration.getDescription(), migration.getInstalledBy()));
            } else if (state == MigrationState.PENDING && version.compareTo(target) <= 0) {
                unapplied = true;
                pending.add(version);
            } else if (state == MigrationState.ABOVE_TARGET && version.compareTo(target) > 0) {
                unapplied = true;
            } else {
                throw new Rejected("Unexpected migration history at " + label(version) + " (" + state
                        + "). Inspect the schema and Flyway history.");
            }
        }
        if (!knownTarget) {
            throw new Rejected("The requested target version is absent from the packaged migrations.");
        }
        return new History(List.copyOf(applied), List.copyOf(pending));
    }

    static void verifyValidation(ValidateResult result) {
        if (!result.validationSuccessful) {
            throw new Rejected("Flyway validation failed. Inspect the existing history and packaged migration checksums.");
        }
    }

    static void verifyEmptyApplicationSchema(DataSource dataSource, String schema) throws SQLException {
        try (var connection = dataSource.getConnection();
             var query = connection.prepareStatement("""
                     SELECT (SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA=? AND TABLE_NAME<>?)
                          + (SELECT COUNT(*) FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA=?)
                          + (SELECT COUNT(*) FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA=?)
                          + (SELECT COUNT(*) FROM information_schema.EVENTS WHERE EVENT_SCHEMA=?)
                     """)) {
            query.setString(1, schema);
            query.setString(2, TABLE);
            query.setString(3, schema);
            query.setString(4, schema);
            query.setString(5, schema);
            try (var row = query.executeQuery()) {
                if (!row.next() || row.getInt(1) != 0) {
                    throw new Rejected("An empty Flyway checkpoint contains application objects. Inspect for partial DDL before retrying.");
                }
            }
        }
    }

    static void readRanks(Statement statement, boolean lock) throws SQLException {
        // Fully consume each read before issuing the next statement.
        try (var rows = statement.executeQuery("SELECT installed_rank FROM " + TABLE + (lock ? " FOR UPDATE" : ""))) {
            while (rows.next()) {
                // The locking read uses Flyway's transaction.
            }
        }
    }

    record Applied(MigrationVersion version, int rank, int checksum, String script, String description,
                           String installedBy) {
    }

    record History(List<Applied> applied, List<MigrationVersion> pending) {
        MigrationVersion current() {
            return applied.isEmpty() ? null : applied.getLast().version();
        }
    }

}

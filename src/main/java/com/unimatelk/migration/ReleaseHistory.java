package com.unimatelk.migration;

import org.flywaydb.core.api.MigrationVersion;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static com.unimatelk.migration.ReleaseManifest.reject;

final class ReleaseHistory {
    private ReleaseHistory() {
    }

    record Row(int rank, String version, String description, String type, String script, Integer checksum,
               String installedBy, String installedOn, Integer executionTime, Integer success) {
        boolean matches(MigrationHistory.Applied applied) {
            return rank == applied.rank() && applied.version().getVersion().equals(version)
                    && Objects.equals(description, applied.description()) && "SQL".equals(type)
                    && Objects.equals(script, applied.script()) && Objects.equals(checksum, applied.checksum())
                    && installedBy != null && Objects.equals(installedBy, applied.installedBy())
                    && installedOn != null && executionTime != null && Integer.valueOf(1).equals(success);
        }
    }

    static List<Row> read(DataSource source) throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            return read(statement, false);
        }
    }

    static List<Row> read(Statement statement, boolean lock) {
        var rows = new ArrayList<Row>();
        try (var result = statement.executeQuery("""
                SELECT installed_rank, version, description, type, script, checksum, installed_by,
                       CAST(installed_on AS CHAR), execution_time, CAST(success AS SIGNED)
                FROM flyway_schema_history ORDER BY installed_rank""" + (lock ? " FOR UPDATE" : ""))) {
            while (result.next()) {
                rows.add(new Row(result.getInt(1), result.getString(2), result.getString(3), result.getString(4),
                        result.getString(5), result.getObject(6, Integer.class), result.getString(7), result.getString(8),
                        result.getObject(9, Integer.class), result.getObject(10, Integer.class)));
            }
        } catch (SQLException failure) {
            throw reject("HISTORY", "INVALID_HISTORY");
        }
        return List.copyOf(rows);
    }

    static void matchesLogical(List<Row> raw, List<MigrationHistory.Applied> logical) {
        if (raw.size() != logical.size()) {
            throw reject("HISTORY", "INVALID_HISTORY");
        }
        for (int i = 0; i < raw.size(); i++) {
            if (!raw.get(i).matches(logical.get(i))) {
                throw reject("HISTORY", "INVALID_HISTORY");
            }
        }
    }

    static void unchanged(List<Row> expected, List<Row> observed) {
        if (!expected.equals(observed)) {
            throw reject("HISTORY", "HISTORY_CHANGED");
        }
    }

    static void advance(List<Row> raw, List<MigrationHistory.Applied> logical, List<Row> nextRaw,
                        MigrationHistory.History next, MigrationVersion version) {
        if (nextRaw.size() != raw.size() + 1 || next.applied().size() != logical.size() + 1
                || !version.equals(next.current()) || !logical.equals(next.applied().subList(0, logical.size()))) {
            throw reject("HISTORY", "INVALID_HISTORY");
        }
        unchanged(raw, nextRaw.subList(0, raw.size()));
        matchesLogical(nextRaw, next.applied());
    }
}

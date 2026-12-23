package com.unimatelk.migration;

import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import static com.unimatelk.migration.ReleaseManifest.Rejected;
import static com.unimatelk.migration.ReleaseManifest.reject;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReleaseSafetyTest {
    private static final MigrationVersion V1 = MigrationVersion.fromVersion("1");
    private static final MigrationVersion V2 = MigrationVersion.fromVersion("2");
    private static final ReleaseHistory.Row ONE = row(1, "1", "init", 101, 0, 1);
    private static final ReleaseHistory.Row TWO = row(2, "2", "reports", 202, 0, 1);
    private static final MigrationHistory.Applied FIRST =
            new MigrationHistory.Applied(V1, 1, 101, "V1__init.sql", "init", "migrator");
    private static final MigrationHistory.Applied SECOND =
            new MigrationHistory.Applied(V2, 2, 202, "V2__reports.sql", "reports", "migrator");

    private static ReleaseHistory.Row row(int rank, String version, String description, int checksum, int duration, int success) {
        return new ReleaseHistory.Row(rank, version, description, "SQL", "V" + version + "__" + description + ".sql",
                checksum, "migrator", "2026-12-22 12:00:00", duration, success);
    }

    @Test
    void exactHistoryDetectsChangedRemovedInsertedAndFailedRows() {
        var prior = List.of(ONE);
        assertDoesNotThrow(() -> ReleaseHistory.unchanged(prior, prior));
        for (var changed : List.of(List.<ReleaseHistory.Row>of(), List.of(ONE, TWO),
                List.of(row(1, "1", "init", 101, 1, 1)), List.of(row(1, "1", "init", 100, 0, 1)),
                List.of(row(1, "1", "init", 101, 0, 0)))) {
            assertEquals("HISTORY HISTORY_CHANGED",
                    assertThrows(Rejected.class, () -> ReleaseHistory.unchanged(prior, changed)).code);
        }
    }

    @Test
    void validProgressionPreservesTheCompleteCapturedPrefix() {
        var first = new MigrationHistory.History(List.of(FIRST), List.of(V2));
        var second = new MigrationHistory.History(List.of(FIRST, SECOND), List.of());
        ReleaseHistory.advance(List.of(), List.of(), List.of(ONE), first, V1);
        ReleaseHistory.advance(List.of(ONE), first.applied(), List.of(ONE, TWO), second, V2);
        var changed = row(1, "1", "init", 101, 1, 1);
        assertThrows(Rejected.class,
                () -> ReleaseHistory.advance(List.of(ONE), first.applied(), List.of(changed, TWO), second, V2));
        assertThrows(Rejected.class,
                () -> ReleaseHistory.advance(List.of(ONE), first.applied(), List.of(ONE, TWO), second, V1));
    }

    @Test
    void successfulLogicalPrefixRequiresExactChecksumAndSuccessfulRawRows() {
        ReleaseHistory.matchesLogical(List.of(ONE), List.of(FIRST));
        assertThrows(Rejected.class, () -> ReleaseHistory.matchesLogical(List.of(row(1, "1", "init", 102, 0, 1)), List.of(FIRST)));
        assertThrows(Rejected.class, () -> ReleaseHistory.matchesLogical(List.of(row(1, "1", "init", 101, 0, 2)), List.of(FIRST)));
        var incomplete = new ReleaseHistory.Row(1, "1", "init", "SQL", "V1__init.sql", null, "migrator", null, 0, 1);
        assertThrows(Rejected.class, () -> ReleaseHistory.matchesLogical(List.of(incomplete), List.of(FIRST)));
    }

    @Test
    void approvalEnrollmentTrustAndAuthorityUseExactBytes() {
        var approved = "generation-1".getBytes(UTF_8);
        String fingerprint = ReleaseManifest.sha256(approved);
        ReleaseOperation.verifyBytes(approved, fingerprint, "AUTHORITY_MISMATCH");
        for (String change : List.of("generation-2", "changed approval", "changed enrollment", "changed trust")) {
            String reason = change.equals("changed trust") ? "ARTIFACT_OR_TRUST_MISMATCH" : "AUTHORITY_MISMATCH";
            assertEquals("ADMISSION " + reason, assertThrows(Rejected.class,
                    () -> ReleaseOperation.verifyBytes(change.getBytes(UTF_8), fingerprint, reason)).code);
        }
    }

    @Test
    void invalidationDuringHandshakeClosesTheConnectionBeforeTargetProbes() throws Exception {
        var target = mock(ReleaseMigrationTarget.class);
        var connection = mock(Connection.class);
        var operation = mock(ReleaseOperation.class);
        when(target.admitConnection(connection, operation)).thenCallRealMethod();
        doThrow(reject("ADMISSION", "AUTHORITY_MISMATCH")).when(operation).verifyStillAdmitted();
        assertThrows(Rejected.class, () -> target.admitConnection(connection, operation));
        verify(target, never()).verify(connection);
        verify(connection).close();
    }

    @Test
    void authorityChangeAfterTargetValidationClosesTheConnection() throws Exception {
        var target = mock(ReleaseMigrationTarget.class);
        var connection = mock(Connection.class);
        var operation = mock(ReleaseOperation.class);
        when(target.admitConnection(connection, operation)).thenCallRealMethod();
        doNothing().doThrow(reject("ADMISSION", "AUTHORITY_MISMATCH")).when(operation).verifyStillAdmitted();
        assertThrows(Rejected.class, () -> target.admitConnection(connection, operation));
        var ordered = inOrder(target, operation, connection);
        ordered.verify(operation).verifyStillAdmitted();
        ordered.verify(target).verify(connection);
        ordered.verify(operation).verifyStillAdmitted();
        ordered.verify(connection).close();
    }

    @Test
    void authorityOrDeadlineFailureDuringEvidencePreventsSqlAdmission() throws Exception {
        var target = mock(ReleaseMigrationTarget.class);
        var connection = mock(Connection.class);
        var statement = mock(Statement.class);
        var operation = mock(ReleaseOperation.class);
        var context = mock(Context.class);
        var migration = mock(MigrationInfo.class);
        when(context.getConnection()).thenReturn(connection);
        when(context.getMigrationInfo()).thenReturn(migration);
        when(migration.getVersion()).thenReturn(V1);
        when(target.verify(connection)).thenReturn(123L);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(mock(ResultSet.class));
        for (String reason : List.of("AUTHORITY_MISMATCH", "DEADLINE_EXPIRED")) {
            doThrow(reject("ADMISSION", reason)).when(operation).beforeSql("1", 123L);
            var callback = new ReleaseMigrationRunner.BeforeMigration(target, operation, V1, List.of());
            assertEquals("ADMISSION " + reason,
                    assertThrows(Rejected.class, () -> callback.handle(Event.BEFORE_EACH_MIGRATE, context)).code);
            assertFalse(callback.started);
        }
    }
}

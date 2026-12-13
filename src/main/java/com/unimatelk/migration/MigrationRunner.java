package com.unimatelk.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.flywaydb.core.api.logging.Log;
import org.flywaydb.core.api.logging.LogCreator;
import org.flywaydb.core.api.output.ValidateResult;
import org.flywaydb.core.internal.exception.FlywayMigrateException;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static com.unimatelk.migration.MigrationTarget.Rejected;

/** Invoked as a separate process. It does not create a Spring application context. */
public final class MigrationRunner {
    static final String FLYWAY_VERSION = "11.14.1";
    private static final String LOCATION = "classpath:db/migration";
    private static final String TABLE = "flyway_schema_history";

    private MigrationRunner() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (Arrays.equals(args, new String[]{"--help"})) {
            out.println("""
                    Verify and migrate a disposable loopback MySQL 8.4.13 instance.
                    --jdbc-url jdbc:mysql://127.0.0.1:PORT/SCHEMA --schema SCHEMA
                    --account USER@127.0.0.1 --datadir DIRECTORY --server-uuid UUID
                    --password-file FILE --current empty|VERSION --target VERSION
                    """);
            return 0;
        }
        try {
            MigrationTarget target = MigrationTarget.parse(args);
            verifyFlywayVersion();
            migrate(target, out);
            return 0;
        } catch (Exception failure) {
            reportFailure(failure, err);
            return 1;
        }
    }

    private static void migrate(MigrationTarget target, PrintStream out) throws IOException, SQLException {
        Path marker = target.attemptFile();
        Set<OpenOption> options = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        // CREATE_NEW both excludes a concurrent C1 run and leaves a durable stop after interruption.
        FileChannel journal;
        try {
            journal = FileChannel.open(marker, options, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (FileAlreadyExistsException interrupted) {
            throw new Rejected("An unfinished migration attempt exists for this schema. Inspect its attempt marker and database state before authorizing recovery.");
        }

        var attempt = new Attempt(journal);
        boolean completed = false;
        String resultLine;
        try (journal) {
            attempt.record("current=" + label(target.current()) + " target=" + target.target());
            DataSource dataSource = target.dataSource(id -> out.printf("Verified MySQL connection id=%d%n", id));
            Flyway flyway = Flyway.configure().dataSource(dataSource).locations(LOCATION)
                    .schemas(target.schema()).defaultSchema(target.schema()).table(TABLE)
                    .target(target.target()).createSchemas(false).baselineOnMigrate(false).cleanDisabled(true)
                    .outOfOrder(false).group(false).skipDefaultCallbacks(true).validateMigrationNaming(true)
                    .validateOnMigrate(true).ignoreMigrationPatterns("versioned:pending")
                    .connectRetries(0).loggers(QuietFlywayLog.class.getName()).callbacks(attempt).load();

            History before = readHistory(flyway, target);
            if (!java.util.Objects.equals(before.current(), target.current())) {
                throw new Rejected("Expected current version " + label(target.current()) + ", found " + label(before.current()) + ".");
            }
            if (before.applied().isEmpty()) {
                verifyEmptyApplicationSchema(dataSource, target.schema());
            }
            verifyValidation(flyway.validateWithResult());
            out.printf("Verified MySQL %s, Flyway %s, %s, %s, %s; current=%s target=%s%n",
                    MigrationTarget.MYSQL_VERSION, FLYWAY_VERSION, LOCATION, target.url(), target.account(),
                    label(before.current()), target.target());

            attempt.expected = before.pending();
            var result = flyway.migrate();
            History after = readHistory(flyway, target);
            verifyValidation(flyway.validateWithResult());
            if (!result.success || result.migrationsExecuted != before.pending().size()
                    || !target.target().equals(after.current()) || !after.pending().isEmpty()
                    || after.applied().size() != before.applied().size() + before.pending().size()
                    || !after.applied().subList(0, before.applied().size()).equals(before.applied())) {
                throw new Rejected("Final history does not match the validated migration plan and its prior successful rows.");
            }
            resultLine = "SUCCESS migrations=" + result.migrationsExecuted + " history=" + after.applied().size()
                    + " current=" + after.current();
            completed = true;
        } catch (IOException | SQLException | RuntimeException failure) {
            throw new AttemptFailure(failure, attempt.version, attempt.started, attempt.historyLockDenied);
        } finally {
            if (completed || !attempt.started) {
                Files.delete(marker);
            }
        }
        out.println(resultLine);
    }

    private static History readHistory(Flyway flyway, MigrationTarget target) {
        List<MigrationInfo> migrations = Arrays.stream(flyway.info().all()).sorted().toList();
        var applied = new ArrayList<Applied>();
        var pending = new ArrayList<MigrationVersion>();
        boolean unapplied = false;
        boolean knownTarget = false;
        for (MigrationInfo migration : migrations) {
            MigrationVersion version = migration.getVersion();
            if (version == null || !migration.getType().name().equals("SQL")) {
                throw new Rejected("Migration history contains an unexpected non-versioned SQL entry or a baseline.");
            }
            knownTarget |= version.equals(target.target());
            MigrationState state = migration.getState();
            if (state == MigrationState.SUCCESS && !unapplied && version.compareTo(target.target()) <= 0
                    && Integer.valueOf(applied.size() + 1).equals(migration.getInstalledRank())
                    && migration.getAppliedChecksum() != null && migration.isChecksumMatching()) {
                applied.add(new Applied(version, migration.getInstalledRank(), migration.getAppliedChecksum(),
                        migration.getScript(), migration.getDescription(), migration.getInstalledBy()));
            } else if (state == MigrationState.PENDING && version.compareTo(target.target()) <= 0) {
                unapplied = true;
                pending.add(version);
            } else if (state == MigrationState.ABOVE_TARGET && version.compareTo(target.target()) > 0) {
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

    private static void verifyValidation(ValidateResult result) {
        if (!result.validationSuccessful) {
            throw new Rejected("Flyway validation failed. Inspect the existing history and packaged migration checksums.");
        }
    }

    private static void verifyEmptyApplicationSchema(DataSource dataSource, String schema) throws SQLException {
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

    private static void reportFailure(Exception failure, PrintStream err) {
        var attempt = findCause(failure, AttemptFailure.class);
        var rejected = findCause(failure, Rejected.class);
        var migration = findCause(failure, FlywayMigrateException.class);
        var sql = findCause(failure, SQLException.class);
        MigrationVersion version = migration != null ? migration.getMigration().getVersion() : attempt != null ? attempt.version : null;
        err.println("FAILED version=" + (version == null ? "unknown" : label(version))
                + " SQLSTATE=" + (sql == null ? "unavailable" : safeSqlState(sql.getSQLState()))
                + " error=" + (sql == null ? "unavailable" : sql.getErrorCode())
                + (migration != null && migration.getLineNumber() > 0 ? " line=" + migration.getLineNumber() : ""));
        if ((attempt != null && attempt.historyLockDenied) || isHistoryLockDenied(sql)) {
            err.println("Flyway history lock denied. Have the disposable DBA verify SELECT and provision UPDATE (installed_rank)"
                    + " on flyway_schema_history for the migration account. C1 verifies the lock again before running migration SQL.");
        } else if (rejected != null) {
            err.println(rejected.getMessage());
        } else if (sql != null && sql.getErrorCode() == 1419) {
            err.println("MySQL rejected trigger creation under the verified binary logging policy.");
        } else if (sql == null) {
            err.println("The migration command could not complete. Check the protected inputs and the disposable instance.");
        }
        if (attempt != null && attempt.started) {
            err.println("DDL may have committed. The attempt marker and Flyway history are retained. Inspect both before recovery.");
        } else {
            err.println("No application migration SQL was started by this invocation. Flyway may have created its history table.");
        }
    }

    private static boolean isHistoryLockDenied(SQLException error) {
        if (error == null || !"42000".equals(error.getSQLState()) || error.getErrorCode() != 1142) {
            return false;
        }
        String message = error.getMessage();
        return message != null && message.startsWith("SELECT with locking clause")
                && message.endsWith("for table '" + TABLE + "'");
    }

    private static String safeSqlState(String state) {
        return state != null && state.matches("[A-Z0-9]{5}") ? state : "unavailable";
    }

    private static <T extends Throwable> T findCause(Throwable failure, Class<T> type) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return type.cast(cause);
            }
        }
        return null;
    }

    private static void verifyFlywayVersion() throws IOException {
        try (var version = Flyway.class.getResourceAsStream("/org/flywaydb/core/internal/version.txt")) {
            if (version == null || !FLYWAY_VERSION.equals(new String(version.readAllBytes(), StandardCharsets.UTF_8).strip())) {
                throw new Rejected("The packaged Flyway version must be " + FLYWAY_VERSION + ".");
            }
        }
    }

    private static String label(MigrationVersion version) {
        if (version == null) {
            return "empty";
        }
        String text = version.getVersion();
        return text.matches("[0-9]+(?:\\.[0-9]+)*") ? text : "unrecognized";
    }

    private record Applied(MigrationVersion version, int rank, int checksum, String script, String description,
                           String installedBy) {
    }

    private record History(List<Applied> applied, List<MigrationVersion> pending) {
        MigrationVersion current() {
            return applied.isEmpty() ? null : applied.getLast().version();
        }
    }

    private static final class AttemptFailure extends RuntimeException {
        private final MigrationVersion version;
        private final boolean started;
        private final boolean historyLockDenied;

        AttemptFailure(Exception cause, MigrationVersion version, boolean started, boolean historyLockDenied) {
            super(cause);
            this.version = version;
            this.started = started;
            this.historyLockDenied = historyLockDenied;
        }
    }

    private static final class Attempt implements Callback {
        private final FileChannel journal;
        private List<MigrationVersion> expected = List.of();
        private int next;
        private MigrationVersion version;
        private boolean started;
        private boolean historyLockDenied;

        Attempt(FileChannel journal) {
            this.journal = journal;
        }

        void record(String line) throws IOException {
            ByteBuffer bytes = StandardCharsets.UTF_8.encode(line + "\n");
            while (bytes.hasRemaining()) {
                journal.write(bytes);
            }
            journal.force(true);
        }

        @Override public boolean supports(Event event, Context context) { return event == Event.BEFORE_EACH_MIGRATE; }
        @Override public boolean canHandleInTransaction(Event event, Context context) { return true; }
        @Override public String getCallbackName() { return "verify history lock before migration SQL"; }

        @Override
        public void handle(Event event, Context context) {
            version = context.getMigrationInfo().getVersion();
            if (next >= expected.size() || !expected.get(next).equals(version)) {
                throw new Rejected("The active Flyway migration differs from the validated plan.");
            }
            try (var statement = context.getConnection().createStatement()) {
                // Separate the SELECT permission check from the locking read's additional permission.
                try (var rows = statement.executeQuery("SELECT installed_rank FROM " + TABLE)) {
                    while (rows.next()) {
                        // Fully consume the read before sending the locking query.
                    }
                }
                try (var rows = statement.executeQuery("SELECT installed_rank FROM " + TABLE + " FOR UPDATE")) {
                    while (rows.next()) {
                        // Keep the locks in Flyway's transaction.
                    }
                } catch (SQLException denied) {
                    historyLockDenied = "42000".equals(denied.getSQLState())
                            && (denied.getErrorCode() == 1142 || denied.getErrorCode() == 1143);
                    throw denied;
                }
                record("starting=" + label(version));
                started = true;
                next++;
            } catch (SQLException | IOException failure) {
                throw new FlywayException("Migration pre-execution check failed", failure);
            }
        }
    }

    /** Operator output is emitted above from verified metadata, never from library diagnostics. */
    public static final class QuietFlywayLog implements LogCreator, Log {
        @Override public Log createLogger(Class<?> type) { return this; }
        @Override public boolean isDebugEnabled() { return false; }
        @Override public void debug(String message) { }
        @Override public void info(String message) { }
        @Override public void warn(String message) { }
        @Override public void error(String message) { }
        @Override public void error(String message, Exception exception) { }
        @Override public void notice(String message) { }
    }
}


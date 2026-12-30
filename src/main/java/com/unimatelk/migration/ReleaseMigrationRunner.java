package com.unimatelk.migration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static com.unimatelk.migration.MigrationHistory.*;
import static com.unimatelk.migration.ReleaseManifest.Rejected;
import static com.unimatelk.migration.ReleaseManifest.reject;
import static com.unimatelk.migration.ReleaseOperation.ROOT;

/** Invoked by the protected release launcher. This command uses Flyway directly. */
public final class ReleaseMigrationRunner {
    private static final String LAUNCHER = "org.springframework.boot.loader.launch.PropertiesLauncher";

    private ReleaseMigrationRunner() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (Arrays.equals(args, new String[]{"--help"})) {
            out.println("""
                    UniMateLK release migration (requires DBA admission)
                    --attempt UUID --current empty|VERSION --target VERSION
                    Inputs are read from the protected release directory.
                    """);
            return 0;
        }
        try {
            var invocation = Invocation.parse(args);
            verifyOverrides(System.getenv(), System.getProperties().stringPropertyNames(),
                    ManagementFactory.getRuntimeMXBean().getInputArguments());
            execute(invocation, Clock.systemUTC(), out);
            return 0;
        } catch (Exception | LinkageError failure) {
            err.println(failureCode(failure));
        }
        err.println("CLOSURE CLOSURE_PENDING_IF_CLAIMED");
        return 1;
    }

    private static String failureCode(Throwable failure) {
        // Flyway and JDBC may wrap a callback rejection. Never print their messages or stack traces.
        for (int depth = 0; failure != null && depth < 16; depth++, failure = failure.getCause()) {
            if (failure instanceof Rejected rejected && rejected.code != null) {
                return rejected.code;
            }
        }
        return "ADMISSION INVALID_ADMISSION";
    }

    private static void execute(Invocation invocation, Clock clock, PrintStream out) throws Exception {
        ReleaseOperation.runnerUid();
        try (var supervisor = ReleaseOperation.Supervisor.connect(ROOT)) {
            Path attempt = ROOT.resolve("attempts").resolve(invocation.attempt().toString());
            byte[] reservation = ReleaseOperation.protectedRecord(ROOT.resolve("operation.json"));
            byte[] approvalBytes = ReleaseOperation.protectedRecord(attempt.resolve("approval.json"));
            var approval = ReleaseManifest.read(approvalBytes);
            if (!approval.attemptId().equals(invocation.attempt()) || !approval.current().equals(invocation.current())
                    || !approval.target().equals(invocation.target())) {
                throw reject("ADMISSION", "INVALID_ADMISSION");
            }
            byte[] enrollment = ReleaseOperation.protectedRecord(attempt.resolve("target.json"));
            var target = ReleaseMigrationTarget.read(enrollment, approval);
            var operation = ReleaseOperation.open(ROOT, supervisor, approval, reservation, approvalBytes, enrollment, target.targetEpoch(), clock);
            Path artifact = attempt.resolve("release.jar");
            Path hosts = attempt.resolve("hosts");
            verifyLauncher(artifact);
            var scripts = approvedScripts(approval, artifact);
            if (!hosts.toString().equals(System.getProperty("jdk.net.hosts.file"))) {
                throw reject("LAUNCH", "UNAPPROVED_LAUNCHER");
            }
            Path trustStore = attempt.resolve("trust.p12");
            try {
                target.verifyHostMapping(ReleaseOperation.protectedRecord(hosts));
                target.verifyResolution();
            } catch (Rejected | IOException failure) {
                throw reject("TARGET", "INVALID_TARGET");
            }
            try {
                target.verifyTrustStore(ReleaseOperation.trustBytes(trustStore));
            } catch (Exception failure) {
                throw reject("LAUNCH", "ARTIFACT_OR_TRUST_MISMATCH");
            }
            operation.verifyStillAdmitted();
            var dataSource = target.dataSource(trustStore, supervisor.takePassword(), operation);
            int count = migrate(approval, target, operation, dataSource, scripts);
            operation.closurePending();
            out.printf("Validated release checkpoint %s after %d migration(s). CLOSURE CLOSURE_PENDING%n",
                    approval.target(), count);
        }
    }

    private static List<String> approvedScripts(ReleaseManifest approval, Path artifact) {
        try {
            verifyFlywayVersion();
            return approval.verifyArtifact(artifact, ReleaseMigrationRunner.class.getClassLoader());
        } catch (Rejected | MigrationTarget.Rejected | IOException failure) {
            throw reject("LAUNCH", "ARTIFACT_OR_TRUST_MISMATCH");
        }
    }

    private static void verifyLauncher(Path artifact) throws Exception {
        ReleaseOperation.protectedFile(artifact);
        var loaderClass = Class.forName(LAUNCHER, false, ClassLoader.getSystemClassLoader());
        Path launchedArtifact = Path.of(loaderClass.getProtectionDomain().getCodeSource().getLocation().toURI());
        if (!LAUNCHER.equals(System.getProperty("sun.java.command", "").split(" ", 2)[0])
                || !ReleaseMigrationRunner.class.getName().equals(System.getProperty("loader.main"))
                || !Files.isSameFile(artifact, launchedArtifact)
                || !Files.isSameFile(artifact, Path.of(System.getProperty("java.class.path", "")))
                || !verifiedClasspath(artifact, ReleaseMigrationRunner.class.getClassLoader())) {
            throw reject("LAUNCH", "UNAPPROVED_LAUNCHER");
        }
    }

    private static boolean verifiedClasspath(Path artifact, ClassLoader classLoader) {
        if (!(classLoader instanceof URLClassLoader loader) || Thread.currentThread().getContextClassLoader() != loader
                || loader.getParent() != ClassLoader.getSystemClassLoader()) {
            return false;
        }
        String base = "jar:nested:" + artifact.toUri().getRawPath() + "/!BOOT-INF/";
        String classes = base + "classes/!/";
        return classes.equals(ReleaseMigrationRunner.class.getProtectionDomain().getCodeSource().getLocation().toExternalForm())
                && Arrays.stream(loader.getURLs()).allMatch(url -> {
                    String location = url.toExternalForm();
                    return location.equals(classes) || (location.startsWith(base)
                            && location.substring(base.length()).matches("lib/[a-zA-Z0-9_.+-]+\\.jar!/"));
                });
    }

    static void verifyOverrides(Map<String, String> environment, Set<String> properties, List<String> jvmArguments) {
        boolean unsafeEnvironment = environment.keySet().stream().map(key -> key.toUpperCase(Locale.ROOT))
                .anyMatch(key -> key.startsWith("FLYWAY_") || key.startsWith("SPRING_") || key.startsWith("LOADER_")
                        || key.startsWith("MYSQL_") || key.startsWith("UNIMATELK_")
                        || key.startsWith("DYLD_") || key.startsWith("LD_")
                        || Set.of("CLASSPATH", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS").contains(key));
        boolean unsafeProperty = properties.stream().map(key -> key.toLowerCase(Locale.ROOT))
                .anyMatch(key -> (key.startsWith("loader.") && !key.equals("loader.main"))
                        || key.startsWith("flyway.") || key.startsWith("spring.") || key.startsWith("com.mysql.")
                        || key.startsWith("javax.net.ssl.") || key.startsWith("java.security.")
                        || key.startsWith("jdk.tls.") || key.equals("java.net.usesystemproxies")
                        || key.startsWith("socksproxy") || key.startsWith("java.util.logging.config"));
        boolean unsafeJvm = jvmArguments.stream().anyMatch(arg -> arg.startsWith("-javaagent") || arg.startsWith("-agent")
                || arg.startsWith("-Xbootclasspath") || arg.startsWith("--patch-module")
                || arg.startsWith("--upgrade-module-path") || arg.startsWith("--module-path") || arg.startsWith("-Xrun"));
        if (unsafeEnvironment || unsafeProperty || unsafeJvm) {
            throw reject("LAUNCH", "UNAPPROVED_LAUNCHER");
        }
    }

    private static Flyway flyway(DataSource dataSource, ReleaseMigrationTarget target, MigrationVersion version,
                                 Callback... callbacks) {
        return Flyway.configure(ReleaseMigrationRunner.class.getClassLoader()).dataSource(dataSource).locations(LOCATION, "classpath:db/upgrade")
                .schemas(target.schema()).defaultSchema(target.schema()).table(TABLE).target(version)
                .createSchemas(false).baselineOnMigrate(false).cleanDisabled(true).outOfOrder(false).group(false)
                .skipDefaultCallbacks(true).validateMigrationNaming(true).validateOnMigrate(true)
                .placeholderReplacement(false).ignoreMigrationPatterns("versioned:pending").connectRetries(0)
                .loggers(MigrationRunner.QuietFlywayLog.class.getName()).callbacks(callbacks).load();
    }

    static int migrate(ReleaseManifest approval, ReleaseMigrationTarget target, ReleaseOperation operation,
                       DataSource dataSource, List<String> scripts) throws SQLException, IOException {
        var requested = MigrationVersion.fromVersion(approval.target());
        var current = approval.current().equals("empty") ? null : MigrationVersion.fromVersion(approval.current());
        var inspection = flyway(dataSource, target, requested);

        // I02 creates and verifies the history table even for an empty checkpoint.
        var priorRows = ReleaseHistory.read(dataSource);
        var before = checkedHistory(inspection, requested, scripts);
        ReleaseHistory.matchesLogical(priorRows, before.applied());
        if (!Objects.equals(before.current(), current)) {
            throw reject("HISTORY", "INVALID_HISTORY");
        }
        try {
            if (current == null) {
                verifyEmptyApplicationSchema(dataSource, target.schema());
            }
            verifyValidation(inspection.validateWithResult());
        } catch (MigrationTarget.Rejected failure) {
            throw reject("HISTORY", "INVALID_HISTORY");
        }
        ReleaseHistory.unchanged(priorRows, ReleaseHistory.read(dataSource));
        if (before.pending().isEmpty()) {
            return 0;
        }

        // Flyway 11.14.1 inserts history after AFTER_EACH_MIGRATE. A bounded invocation per version
        // lets us observe the inserted row before admitting the next version and preserve every field.
        operation.startMutation();
        var rows = priorRows;
        var logical = before.applied();
        for (var version : before.pending()) {
            var callback = new BeforeMigration(target, operation, version, rows);
            var step = flyway(dataSource, target, version, callback);
            operation.verifyStillAdmitted();
            var result = step.migrate();
            if (!result.success || result.migrationsExecuted != 1 || !callback.started) {
                throw reject("HISTORY", "INVALID_HISTORY");
            }
            var nextHistory = checkedHistory(inspection, requested, scripts);
            var nextRows = ReleaseHistory.read(dataSource);
            ReleaseHistory.advance(rows, logical, nextRows, nextHistory, version);
            rows = nextRows;
            logical = nextHistory.applied();
        }
        try {
            verifyValidation(inspection.validateWithResult());
        } catch (MigrationTarget.Rejected failure) {
            throw reject("HISTORY", "INVALID_HISTORY");
        }
        var after = checkedHistory(inspection, requested, scripts);
        ReleaseHistory.unchanged(rows, ReleaseHistory.read(dataSource));
        if (!requested.equals(after.current()) || !after.pending().isEmpty() || !after.applied().equals(logical)) {
            throw reject("HISTORY", "INVALID_HISTORY");
        }
        return before.pending().size();
    }

    private static History checkedHistory(Flyway flyway, MigrationVersion requested, List<String> scripts) {
        try {
            return readHistory(flyway, requested, scripts);
        } catch (MigrationTarget.Rejected failure) {
            throw reject("HISTORY", "INVALID_HISTORY");
        }
    }

    record Invocation(UUID attempt, String current, String target) {
        static Invocation parse(String[] args) {
            var options = new HashMap<String, String>();
            for (int i = 0; i < args.length; i += 2) {
                if (i + 1 == args.length || !Set.of("--attempt", "--current", "--target").contains(args[i])
                        || options.putIfAbsent(args[i], args[i + 1]) != null) {
                    throw new Rejected("Specify an attempt and explicit current and target checkpoints. See --help.");
                }
            }
            if (options.size() != 3) {
                throw new Rejected("Specify an attempt and explicit current and target checkpoints. See --help.");
            }
            String current = options.get("--current");
            String target = options.get("--target");
            ReleaseManifest.checkpoints(current, target);
            return new Invocation(ReleaseManifest.uuid(options.get("--attempt")), current, target);
        }
    }

    static final class BeforeMigration implements Callback {
        private final ReleaseMigrationTarget target;
        private final ReleaseOperation operation;
        private final MigrationVersion expected;
        private final List<ReleaseHistory.Row> rows;
        boolean started;

        BeforeMigration(ReleaseMigrationTarget target, ReleaseOperation operation, MigrationVersion expected,
                        List<ReleaseHistory.Row> rows) {
            this.target = target;
            this.operation = operation;
            this.expected = expected;
            this.rows = rows;
        }

        @Override public boolean supports(Event event, Context context) { return event == Event.BEFORE_EACH_MIGRATE; }
        @Override public boolean canHandleInTransaction(Event event, Context context) { return true; }
        @Override public String getCallbackName() { return "release history lock and durable SQL admission"; }

        @Override
        public void handle(Event event, Context context) {
            operation.verifyStillAdmitted();
            var version = context.getMigrationInfo().getVersion();
            if (started || !expected.equals(version)) {
                throw reject("PRE_DDL", "INVALID_HISTORY");
            }
            Connection connection = context.getConnection();
            long id;
            try {
                id = target.verify(connection);
            } catch (SQLException failure) {
                throw reject("TARGET", "INVALID_TARGET");
            }
            try (Statement query = connection.createStatement()) {
                ReleaseHistory.unchanged(rows, ReleaseHistory.read(query, false));
                ReleaseHistory.unchanged(rows, ReleaseHistory.read(query, true));
            } catch (SQLException failure) {
                throw reject("PRE_DDL", "INVALID_HISTORY");
            }
            try {
                operation.beforeSql(version.getVersion(), id);
            } catch (IOException failure) {
                throw reject("EVIDENCE", "DURABLE_EVIDENCE_FAILURE");
            }
            try (Statement query = connection.createStatement()) {
                ReleaseHistory.unchanged(rows, ReleaseHistory.read(query, true));
            } catch (SQLException failure) {
                throw reject("PRE_DDL", "INVALID_HISTORY");
            }
            operation.verifyStillAdmitted();
            started = true;
        }
    }
}

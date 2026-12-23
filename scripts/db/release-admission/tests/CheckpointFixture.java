import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Properties;

/** Uses the fixture account and the pinned packaged Flyway, independently of release admission. */
public final class CheckpointFixture {
    public static void main(String[] args) throws Exception {
        var directory = Path.of(args[0]).toRealPath();
        var port = Integer.parseInt(args[1]);
        if (!directory.toString().startsWith("/private/tmp/unimatelk-i02-db-")
                || port <= 1024 || port == 3306) {
            throw new IllegalArgumentException("Disposable fixture required.");
        }
        var user = "i02fixture";
        var password = Files.readString(directory.resolve("credential"));
        var url = "jdbc:mysql://127.0.0.1:" + port + "/i02checkpoint?sslMode=REQUIRED"
                + "&sessionVariables=time_zone='%2B00:00'&connectTimeout=2000";
        var properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        try (var connection = DriverManager.getConnection(url, properties);
             var statement = connection.createStatement();
             var row = statement.executeQuery("SELECT @@server_uuid, @@datadir, @@port, CURRENT_USER()")) {
            if (!row.next() || !args[2].equals(row.getString(1))
                    || !directory.resolve("data").equals(Path.of(row.getString(2)))
                    || row.getInt(3) != port || !"i02fixture@127.0.0.1".equals(row.getString(4))) {
                throw new IllegalStateException("Wrong disposable database identity.");
            }
        }
        var result = Flyway.configure()
                .dataSource(url, user, password)
                .locations("filesystem:" + directory.resolve("migrations"))
                .target(MigrationVersion.fromVersion(args[3]))
                .schemas("i02checkpoint").defaultSchema("i02checkpoint")
                .createSchemas(false).baselineOnMigrate(false).cleanDisabled(true).outOfOrder(false)
                .placeholderReplacement(false).validateMigrationNaming(true)
                .ignoreMigrationPatterns("versioned:pending")
                .load().migrate();
        if (result.migrationsExecuted != Integer.parseInt(args[4])) {
            throw new IllegalStateException("Unexpected migration count.");
        }
    }
}

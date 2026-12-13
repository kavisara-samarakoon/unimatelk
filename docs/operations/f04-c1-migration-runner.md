# F04-C1 one-shot migration runner

The packaged application has two entry points. Normal Spring Boot startup serves the application and excludes Flyway auto-configuration, including under the production profile. The one-shot runner starts Flyway directly, without Spring Boot, HTTP listeners, JPA, or application credentials. F04-C1 accepts a verified disposable local MySQL 8.4.13 instance only.

Use the explicit local-migrate Spring profile to keep the existing development startup behavior on a local development database. Production excludes that profile's Flyway configuration even if both profiles are active. Existing MySQL integration tests opt in only after their disposable-database guard runs.

## Run against a disposable database

Build the existing Maven artifact with JDK 25. Use a pre-created schema and a dedicated migration account, and record the datadir and UUID of the task-owned instance. Give the runner a protected one-line password file owned by the operator, such as a file with mode 0600. Use CURRENT_USER() to confirm the account identity associated with the approved grants.

~~~sh
mvn -o -B -DskipTests package
java -Dloader.main=com.unimatelk.migration.MigrationRunner \
  -cp target/unimatelk-0.0.1-SNAPSHOT.jar \
  org.springframework.boot.loader.launch.PropertiesLauncher \
  --jdbc-url "jdbc:mysql://127.0.0.1:$MYSQL_PORT/$MIGRATION_SCHEMA" \
  --schema "$MIGRATION_SCHEMA" \
  --account "$MIGRATION_ACCOUNT" \
  --datadir "$MYSQL_DATADIR" \
  --server-uuid "$MYSQL_SERVER_UUID" \
  --password-file "$MIGRATION_PASSWORD_FILE" \
  --current "$APPROVED_CURRENT_VERSION" \
  --target "$APPROVED_TARGET_VERSION"
~~~

Set the account in user@127.0.0.1 form. The URL takes a single IPv4 loopback endpoint on the instance's explicit non-default port and a matching schema name. The runner supplies the JDBC TLS options. The datadir must be inside a private, owned directory under /tmp and have an auto.cnf matching the supplied server UUID. Explicitly use empty for a new database and a dotted Flyway version such as 20261211.01 for a populated checkpoint. To verify a no-op after a successful run, pass the now-current version for both arguments.

The runner checks MySQL version, schema, port, datadir, server UUID, authenticated account, binary logging, global and session ROW format and trust setting on every JDBC connection. It requires Flyway 11.14.1 and uses the packaged classpath:db/migration location. It checks that applied history is an ordered prefix with matching checksums, verifies the expected current version, and rejects failed, out-of-order, unmanaged nonempty first-install schemas and unexpected history entries. Baseline-on-migrate, automatic schema creation, clean, and connection retries are disabled. After applying the approved target, it verifies history and prior successful rows again before returning success. The output records the migration count and final version. Status 1 means the invocation did not qualify as successful.

## History bootstrap and interruption

On an empty schema, Flyway can create its empty history table and index. Before any application migration SQL, the runner verifies a SELECT followed by a locking read on flyway_schema_history. With the F04-B grants, missing UPDATE (installed_rank) returns a privilege diagnostic and stops before V1 DDL. A DBA can verify the empty history and schema independently, provision that column grant on the disposable instance, and re-invoke the original empty checkpoint. The runner checks the lock again. An existing partially applied V1 with an empty history is rejected because the schema already has application objects.

The runner creates an exclusive attempt marker beside the disposable datadir, scoped to server UUID and schema. It records the version before each migration's SQL starts. A failed run after that point retains the marker and any Flyway history. A process interruption also leaves the marker, including if MySQL committed DDL before Flyway could write a history row. Repeated invocations refuse the marked attempt. The runner emits SQLSTATE, error number and version when available, and tells the operator when DDL may have committed. Library messages and SQL text are kept out of the output.

Recovery requires reviewing the actual schema, trigger definitions, data and history against the approved checkpoint. Start again from a verified replacement disposable checkpoint when directed by the owner. C1 provides no grant, revoke, repair, baseline, or marker-clear command. The temporary elevation and recovery procedures remain separately authorized.

[Spring Boot packaged entry points](https://docs.spring.io/spring-boot/4.0/specification/executable-jar/property-launcher.html) · [Flyway validation](https://documentation.red-gate.com/flyway/reference/commands/validate) · [MySQL locking reads](https://dev.mysql.com/doc/refman/8.4/en/innodb-locking-reads.html)


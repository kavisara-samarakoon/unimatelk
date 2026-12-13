package com.unimatelk.integration;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class B02MySqlGuardTest {

    @Test
    void guardRejectsMissingOrUnsafeDatabaseConfigBeforeSpringContextRefresh() {
        Map<String, String> valid = Map.of(
                "UNIMATELK_DISPOSABLE_MYSQL_TEST", "true",
                "UNIMATELK_TEST_DB_URL", "jdbc:mysql://127.0.0.1:13307/unimatelk_disposable_test",
                "UNIMATELK_TEST_DB_USERNAME", "unimatelk_test",
                "UNIMATELK_TEST_DB_PASSWORD", "SyntheticTestPass123!"
        );
        Map<String, Object> resolved = B02MySqlIntegrationTest.validateDisposableConfig(valid);
        assertEquals("jdbc:mysql://127.0.0.1:13307/unimatelk_disposable_test", resolved.get("spring.datasource.url"));
        assertEquals("validate", resolved.get("spring.jpa.hibernate.ddl-auto"));

        // Opt-in flag missing or false
        assertRejected(without(valid, "UNIMATELK_DISPOSABLE_MYSQL_TEST"));
        assertRejected(with(valid, "UNIMATELK_DISPOSABLE_MYSQL_TEST", "false"));

        // Missing test-only URL even if owner DB_URL were present
        Map<String, String> ownerFallbackAttempt = new HashMap<>(without(valid, "UNIMATELK_TEST_DB_URL"));
        ownerFallbackAttempt.put("DB_URL", "jdbc:mysql://localhost:3306/unimatelk");
        assertRejected(ownerFallbackAttempt);

        // Unsafe ports, hosts, schemas, or credentials
        assertRejected(with(valid, "UNIMATELK_TEST_DB_URL", "jdbc:mysql://127.0.0.1:3306/unimatelk_disposable_test"));
        assertRejected(with(valid, "UNIMATELK_TEST_DB_URL", "jdbc:mysql://127.0.0.1/unimatelk_disposable_test"));
        assertRejected(with(valid, "UNIMATELK_TEST_DB_URL", "jdbc:mysql://db.example.invalid:13307/unimatelk_disposable_test"));
        assertRejected(with(valid, "UNIMATELK_TEST_DB_URL", "jdbc:mysql://127.0.0.1:13307/unimatelk"));
        assertRejected(with(valid, "UNIMATELK_TEST_DB_URL", "jdbc:mysql://127.0.0.1:13307/prod_schema"));
        assertRejected(with(valid, "UNIMATELK_TEST_DB_URL", "jdbc:mysql://127.0.0.1:13307/unimatelk_disposable_test?allowLoadLocalInfile=true"));
        assertRejected(with(valid, "UNIMATELK_TEST_DB_URL", "jdbc:mysql://user@127.0.0.1:13307/unimatelk_disposable_test"));
        assertRejected(with(valid, "UNIMATELK_TEST_DB_USERNAME", "root"));
        assertRejected(with(valid, "UNIMATELK_TEST_DB_USERNAME", "unimatelk_app"));
        assertRejected(without(valid, "UNIMATELK_TEST_DB_PASSWORD"));

        // Initializer fails before any Spring context refresh when env is not configured for isolated run
        if (!"true".equals(System.getenv("UNIMATELK_DISPOSABLE_MYSQL_TEST"))) {
            var guard = new B02MySqlIntegrationTest.DisposableDatabaseGuard();
            var ctx = new GenericApplicationContext();
            assertThrows(IllegalStateException.class, () -> guard.initialize(ctx));
            assertFalse(ctx.isActive());
        }
    }

    private static void assertRejected(Map<String, String> env) {
        assertThrows(IllegalStateException.class, () -> B02MySqlIntegrationTest.validateDisposableConfig(env));
    }

    private static Map<String, String> with(Map<String, String> base, String key, String value) {
        Map<String, String> copy = new HashMap<>(base);
        copy.put(key, value);
        return copy;
    }

    private static Map<String, String> without(Map<String, String> base, String key) {
        Map<String, String> copy = new HashMap<>(base);
        copy.remove(key);
        return copy;
    }
}

package com.unimatelk;

import com.unimatelk.integration.B02MySqlIntegrationTest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextConfiguration;

@SpringBootTest
@ContextConfiguration(initializers = B02MySqlIntegrationTest.DisposableDatabaseGuard.class)
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
class UnimatelkApplicationTests {

    @Test
    void contextLoads() {
    }

    @AfterAll
    static void cleanupUploads() throws Exception { B02MySqlIntegrationTest.cleanupUploadsDir(); }

}

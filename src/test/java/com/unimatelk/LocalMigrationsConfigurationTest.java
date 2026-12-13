package com.unimatelk;

import com.unimatelk.migration.FlywayStartupFilter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

class LocalMigrationsConfigurationTest {
    private final String[] candidates = {FlywayAutoConfiguration.class.getName(), "other.Configuration", null};

    @Test
    void flywayIsExcludedInDefaultAndProdEvenWhenTheFlywayPropertyIsSet() {
        var environment = new MockEnvironment().withProperty("spring.flyway.enabled", "true");
        var filter = new FlywayStartupFilter();
        filter.setEnvironment(environment);
        assertArrayEquals(new boolean[]{false, true, true}, filter.match(candidates, null));
        environment.setActiveProfiles("prod", "local-migrate");
        assertArrayEquals(new boolean[]{false, true, true}, filter.match(candidates, null));
    }

    @Test
    void localOptInLeavesFlywayInTheNormalAutoConfigurationOrdering() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("local-migrate");
        var filter = new FlywayStartupFilter();
        filter.setEnvironment(environment);
        assertArrayEquals(new boolean[]{true, true, true}, filter.match(candidates, null));
    }
}


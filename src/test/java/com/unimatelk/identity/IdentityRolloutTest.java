package com.unimatelk.identity;

import com.unimatelk.service.AdminAuthorization;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class IdentityRolloutTest {
    private final AdminAuthorization admin = mock(AdminAuthorization.class);
    private final JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);

    private ApplicationContextRunner context(String profiles, boolean activated) {
        when(jdbc.sql(anyString()).query(Boolean.class).single()).thenReturn(activated);
        clearInvocations(jdbc);
        return new ApplicationContextRunner()
                .withPropertyValues("spring.profiles.active=" + profiles)
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withBean(AdminAuthorization.class, () -> admin)
                .withBean(JdbcClient.class, () -> jdbc)
                .withBean(DataSource.class, () -> mock(DataSource.class))
                .withUserConfiguration(IdentityRollout.class);
    }

    @Test
    void packagedProductionDefaultRequiresTheDurableMarkerAndChecksStaff() {
        context("prod", true).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getEnvironment().getProperty(IdentityRollout.MODE)).isEqualTo("enforcing");
            verify(admin).verifyStaffConfiguration();
        });
    }

    @Test
    void explicitEnforcingOverrideStillRequiresCutover() {
        context("prod", false).withPropertyValues("app.identity.mode=enforcing").run(ctx ->
                assertThat(ctx.getStartupFailure()).hasRootCauseMessage(
                        "Identity mode and the durable cutover marker disagree. Use maintenance mode."));
    }

    @ParameterizedTest
    @ValueSource(strings = {"compatibility", "", "unknown"})
    void effectiveProductionOverrideFailsBeforeReadingEvenAnUncutDatabase(String value) {
        context("prod,local-migrate", false).withPropertyValues("app.identity.mode=" + value).run(ctx -> {
            assertThat(ctx.getStartupFailure()).isInstanceOf(IllegalStateException.class)
                    .hasMessage("Production requires enforcing identity mode.");
            verifyNoInteractions(jdbc, admin);
        });
    }

    @Test
    void nonProductionCompatibilityRemainsAvailableBeforeCutover() {
        context("local", false).withPropertyValues("app.identity.mode=compatibility").run(ctx -> {
            assertThat(ctx).hasNotFailed();
            verifyNoInteractions(admin);
        });
    }
}

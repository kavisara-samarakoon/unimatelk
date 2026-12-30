package com.unimatelk.identity;

import com.unimatelk.service.AdminAuthorization;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;

import javax.sql.DataSource;

@Configuration(proxyBeanMethods = false)
public class IdentityRollout {
    public static final String MODE = "app.identity.mode";
    public static final String ENFORCING = "enforcing";

    // Check the effective setting before creating any serving beans, even
    // when a protected host override takes precedence over the packaged default.
    @Bean
    @Profile("prod")
    static BeanFactoryPostProcessor requireProductionEnforcement(Environment environment) {
        return factory -> {
            if (!ENFORCING.equals(environment.getProperty(MODE))) {
                throw new IllegalStateException("Production requires enforcing identity mode.");
            }
        };
    }

    @Bean
    @DependsOnDatabaseInitialization
    InitializingBean checkIdentityRollout(JdbcClient jdbc, AdminAuthorization admin, DataSource dataSource,
                                          @Value("${app.identity.mode:compatibility}") String mode) {
        return () -> {
            var activated = jdbc.sql("SELECT enforcement_at IS NOT NULL FROM auth_identity_cutover WHERE id = 1")
                    .query(Boolean.class).single();
            if (!("compatibility".equals(mode) && !activated || ENFORCING.equals(mode) && activated)) {
                throw new IllegalStateException("Identity mode and the durable cutover marker disagree. Use maintenance mode.");
            }
            if (activated) {
                admin.verifyStaffConfiguration();
                if (dataSource instanceof HikariDataSource hikari) {
                    hikari.setConnectionTimeout(Math.min(hikari.getConnectionTimeout(), 1500));
                }
            }
        };
    }
}

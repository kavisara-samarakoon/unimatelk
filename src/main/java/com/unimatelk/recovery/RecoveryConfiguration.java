package com.unimatelk.recovery;

import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.service.AdminAuthorization;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.recovery.enabled", havingValue = "true")
public class RecoveryConfiguration {
    private final Clock clock = Clock.systemUTC();

    @Bean
    RecoveryMailer recoveryMailer(Environment env) {
        return new SmtpRecoveryMailer(env.getProperty("app.recovery.smtp.host", ""),
                env.getProperty("app.recovery.smtp.port", Integer.class, 587),
                env.getProperty("app.recovery.smtp.from", ""),
                env.getProperty("app.recovery.smtp.username", ""),
                env.getProperty("app.recovery.smtp.password", ""));
    }

    @Bean
    RecoveryTokens recoveryTokens(AppUserRepository users, AdminAuthorization admin, Environment env,
                                   ObjectProvider<RecoveryCutover> cutoff) {
        return new RecoveryTokens(users, admin, clock, Duration.ofMinutes(setting(env, "ttl-minutes", 20, 30)),
                cutoff.getIfAvailable());
    }

    @Bean(destroyMethod = "shutdownNow")
    ThreadPoolExecutor recoveryExecutor(Environment env) {
        return new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(setting(env, "queue-capacity", 32, 256)),
                Thread.ofPlatform().daemon().name("password-recovery").factory(),
                new ThreadPoolExecutor.AbortPolicy());
    }

    @Bean
    PasswordRecovery passwordRecovery(RecoveryTokens tokens, RecoveryMailer mailer,
                                      ThreadPoolExecutor recoveryExecutor, Environment env,
                                      ObjectProvider<RecoveryCutover> cutoff) {
        long window = Duration.ofSeconds(setting(env, "rate-window-seconds", 900, 3600)).toMillis();
        return new PasswordRecovery(clock, tokens, mailer, trustedOrigin(env.getProperty("app.recovery.base-url", "")),
                recoveryExecutor, new RecoveryLimits(clock, window, setting(env, "request-global", 120, 10000),
                    setting(env, "request-source", 12, 10000), setting(env, "request-email", 3, 10000)),
                new RecoveryLimits(clock, window, setting(env, "reset-global", 120, 10000),
                    setting(env, "reset-source", 15, 10000), 1), cutoff.getIfAvailable());
    }

    public static URI trustedOrigin(String configured) {
        try {
            var origin = URI.create(configured);
            if ("https".equalsIgnoreCase(origin.getScheme()) && origin.getHost() != null
                    && origin.getUserInfo() == null && origin.getRawQuery() == null && origin.getRawFragment() == null
                    && (origin.getRawPath().isEmpty() || "/".equals(origin.getRawPath()))
                    && origin.getPort() >= -1 && origin.getPort() != 0 && origin.getPort() <= 65535) return origin;
        } catch (IllegalArgumentException invalid) {
            // Do not include the supplied value in a configuration error.
        }
        throw new IllegalArgumentException("Identity email requires a trusted HTTPS application origin.");
    }

    private static int setting(Environment env, String name, int fallback, int max) {
        int value = env.getProperty("app.recovery." + name, Integer.class, fallback);
        if (value < 1 || value > max) throw new IllegalArgumentException("Invalid recovery setting: " + name);
        return value;
    }
}

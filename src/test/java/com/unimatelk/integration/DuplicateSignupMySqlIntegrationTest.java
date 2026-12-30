package com.unimatelk.integration;

import com.jayway.jsonpath.JsonPath;
import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import org.aopalliance.intercept.MethodInterceptor;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.address=127.0.0.1", "spring.web.error.include-message=always"})
@ContextConfiguration(initializers = B02MySqlIntegrationTest.DisposableDatabaseGuard.class)
@EnabledIfEnvironmentVariable(named = "UNIMATELK_DISPOSABLE_MYSQL_TEST", matches = "true")
@Import(DuplicateSignupMySqlIntegrationTest.ProbeConfiguration.class)
class DuplicateSignupMySqlIntegrationTest {
    private static final String PASSWORD = "Synthetic-signup-fixture-1";
    @LocalServerPort int port;
    @Autowired SignupProbe probe;
    @Autowired JdbcTemplate jdbc;
    private final List<String> emails = new ArrayList<>();

    @AfterEach
    void cleanup() {
        probe.race = null;
        probe.invalidSave = null;
        emails.forEach(email -> {
            jdbc.update("DELETE FROM user_public_ids WHERE user_id IN (SELECT id FROM users WHERE email=?)", email);
            jdbc.update("DELETE FROM users WHERE email=?", email);
        });
    }

    @Test
    void normalizedConcurrentSignupsUseTheOrdinaryDuplicateResponse() throws Exception {
        String email = newEmail();
        try (var first = client(); var second = client(); var workers = Executors.newFixedThreadPool(2)) {
            assertEquals(401, get(first, "/api/me").statusCode());
            assertEquals(401, get(second, "/api/me").statusCode());
            var overlap = new Overlap(email);
            probe.race = overlap;
            var a = workers.submit(() -> signup(first, email, "First synthetic signup"));
            var b = workers.submit(() -> signup(second, email.toUpperCase(Locale.ROOT), "Second synthetic signup"));
            var firstResponse = a.get(15, TimeUnit.SECONDS);
            var secondResponse = b.get(15, TimeUnit.SECONDS);
            probe.race = null;
            assertEquals(2, overlap.absentLookups.get());
            assertNotNull(overlap.constraint.get(), "Expected a real MySQL unique-key violation");
            assertEquals(List.of(200, 400), List.of(firstResponse.statusCode(), secondResponse.statusCode()).stream().sorted().toList());
            var winner = firstResponse.statusCode() == 200 ? first : second;
            var loser = winner == first ? second : first;
            var loserResponse = winner == first ? secondResponse : firstResponse;
            assertEquals(1, count("SELECT count(*) FROM users WHERE email=?", email));
            Long id = jdbc.queryForObject("SELECT id FROM users WHERE email=?", Long.class, email);
            var winnerSession = get(winner, "/api/me");
            assertEquals(200, winnerSession.statusCode());
            assertEquals(id.longValue(), JsonPath.<Number>read(winnerSession.body(), "$.id").longValue());
            assertEquals(401, get(loser, "/api/me").statusCode());
            assertEquals(0, count("SELECT count(*) FROM profiles WHERE user_id=?", id));
            assertEquals(0, count("SELECT count(*) FROM preferences WHERE user_id=?", id));

            var retry = signup(loser, email, "Retry after rejection");
            assertEquals(400, retry.statusCode());
            assertEquals(401, get(loser, "/api/me").statusCode());
            System.out.printf("Signup overlap lookups=%d constraint=%s status/body A=%d %s B=%d %s retry=%d %s rows=1 winner=200 loser=401 profiles=0 preferences=0%n",
                    overlap.absentLookups.get(), overlap.constraint.get(), firstResponse.statusCode(), firstResponse.body(),
                    secondResponse.statusCode(), secondResponse.body(), retry.statusCode(), retry.body());
            assertEquals(JsonPath.<String>read(retry.body(), "$.message"), JsonPath.<String>read(loserResponse.body(), "$.message"));
        }
    }

    @Test
    void providerCollisionAndUnrelatedPersistenceFailureKeepTheirOwnResponses() throws Exception {
        String provider = newEmail();
        String unrelated = newEmail();
        jdbc.update("INSERT INTO users(email, name, role, status, auth_provider) VALUES(?, 'Synthetic provider', 'STUDENT', 'ACTIVE', 'GOOGLE')", provider);
        try (var client = client()) {
            var duplicate = signup(client, provider.toUpperCase(Locale.ROOT), "Provider collision");
            assertEquals(400, duplicate.statusCode());
            String duplicateMessage = JsonPath.read(duplicate.body(), "$.message");
            assertTrue(duplicateMessage.contains("already registered"));
            assertEquals(1, count("SELECT count(*) FROM users WHERE email=? AND auth_provider='GOOGLE' AND password_hash IS NULL", provider));
            probe.invalidSave = unrelated;
            var failure = signup(client, unrelated, "Unrelated failure");
            assertEquals(400, failure.statusCode());
            assertNotEquals(duplicateMessage, JsonPath.<String>read(failure.body(), "$.message"));
            assertEquals(0, count("SELECT count(*) FROM users WHERE email=?", unrelated));
            assertEquals(401, get(client, "/api/me").statusCode());
        }
    }

    private String newEmail() {
        String email = "signup-qa-" + System.nanoTime() + "@example.invalid";
        emails.add(email);
        return email;
    }

    private int count(String sql, Object value) { return jdbc.queryForObject(sql, Integer.class, value); }

    private static HttpClient client() {
        return HttpClient.newBuilder().cookieHandler(new CookieManager()).connectTimeout(Duration.ofSeconds(5)).build();
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(8)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> signup(HttpClient client, String email, String name) throws Exception {
        var csrf = JsonPath.parse(get(client, "/api/csrf").body());
        String payload = "{\"email\":\"%s\",\"password\":\"%s\",\"name\":\"%s\"}".formatted(email, PASSWORD, name);
        var request = HttpRequest.newBuilder(uri("/api/auth/signup")).timeout(Duration.ofSeconds(12))
                .header("Content-Type", "application/json").header(csrf.read("$.headerName"), csrf.read("$.token"))
                .POST(HttpRequest.BodyPublishers.ofString(payload)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }

    @TestConfiguration(proxyBeanMethods = false)
    static class ProbeConfiguration {
        @Bean static SignupProbe signupProbe() { return new SignupProbe(); }
    }

    static class SignupProbe implements BeanPostProcessor {
        volatile Overlap race;
        volatile String invalidSave;

        @Override
        public Object postProcessAfterInitialization(Object bean, String name) {
            if (!(bean instanceof AppUserRepository)) return bean;
            var proxy = new ProxyFactory(bean);
            proxy.addAdvice((MethodInterceptor) call -> {
                var current = race;
                String method = call.getMethod().getName();
                if (current != null && method.equals("findByEmail") && current.email.equals(call.getArguments()[0])) {
                    Object actual = call.proceed();
                    assertTrue(actual instanceof Optional<?> result && result.isEmpty());
                    current.absentLookups.incrementAndGet();
                    current.afterLookup.await(8, TimeUnit.SECONDS);
                    return actual;
                }
                if (method.equals("save") && call.getArguments()[0] instanceof AppUser account) {
                    if (account.getEmail().equals(invalidSave)) account.setName("X".repeat(201));
                    try {
                        return call.proceed();
                    } catch (RuntimeException failure) {
                        if (current != null && current.email.equals(account.getEmail())) {
                            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                                if (cause instanceof ConstraintViolationException violation) {
                                    current.constraint.set(violation.getConstraintName());
                                    break;
                                }
                            }
                        }
                        throw failure;
                    }
                }
                return call.proceed();
            });
            return proxy.getProxy();
        }
    }

    static class Overlap {
        final String email;
        final CyclicBarrier afterLookup = new CyclicBarrier(2);
        final AtomicInteger absentLookups = new AtomicInteger();
        final AtomicReference<String> constraint = new AtomicReference<>();

        Overlap(String email) { this.email = email; }
    }
}

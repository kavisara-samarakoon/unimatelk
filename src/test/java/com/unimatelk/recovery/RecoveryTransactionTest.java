package com.unimatelk.recovery;

import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static com.unimatelk.recovery.RecoveryTokensTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercises the Spring transaction proxy with a simulated locked row. */
@SpringJUnitConfig(RecoveryTransactionTest.Fixture.class)
class RecoveryTransactionTest {
    private static final String TOKEN = "A".repeat(43);

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Fixture {
        @Bean RecoveryTokens tokens(AppUserRepository users) {
            return new RecoveryTokens(users, new AdminAuthorization(new CurrentUserService(users), ""),
                    Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofMinutes(20));
        }
    }

    @Autowired RecoveryTokens tokens;
    @MockitoBean AppUserRepository users;
    @MockitoBean PlatformTransactionManager transactions;
    private TransactionStatus transaction;
    private final ReentrantLock row = new ReentrantLock();

    @BeforeEach
    void setup() {
        transaction = mock(TransactionStatus.class);
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenAnswer(call -> {
            row.lock();
            return transaction;
        });
        doAnswer(call -> { row.unlock(); return null; }).when(transactions).commit(transaction);
        doAnswer(call -> { row.unlock(); return null; }).when(transactions).rollback(transaction);
        var account = account(41L);
        account.setResetTokenDigest(RecoveryTokens.digest(TOKEN));
        account.setResetTokenExpiresAt(NOW.plusSeconds(100));
        when(users.lockForResetByDigest(RecoveryTokens.digest(TOKEN))).thenAnswer(call -> {
            assertTrue(row.isHeldByCurrentThread());
            return account.getResetTokenDigest() == null ? Optional.empty() : Optional.of(account);
        });
    }

    @Test
    void concurrentConsumptionUsesSpringTransactionAndOnlyOneRequestCommits() throws Exception {
        try (var workers = Executors.newFixedThreadPool(2)) {
            var one = workers.submit(this::attempt);
            var two = workers.submit(this::attempt);
            assertNotEquals(one.get(5, TimeUnit.SECONDS), two.get(5, TimeUnit.SECONDS));
        }
        verify(transactions).commit(transaction);
        verify(transactions).rollback(transaction);
        verify(users).flush();
    }

    @Test
    void persistenceFailureRollsBackTheTransactionContainingPasswordAndTokenUpdates() {
        doThrow(new DataIntegrityViolationException("Synthetic persistence failure")).when(users).flush();
        assertThrows(DataIntegrityViolationException.class, () -> tokens.consume(TOKEN, NEW_PASSWORD));
        verify(transactions).rollback(transaction);
        verify(transactions, never()).commit(any());
        assertFalse(row.isLocked());
    }

    private boolean attempt() {
        try {
            return tokens.consume(TOKEN, NEW_PASSWORD) == 41L;
        } catch (ResponseStatusException invalid) {
            assertEquals(400, invalid.getStatusCode().value());
            return false;
        }
    }
}

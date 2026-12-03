package com.unimatelk.service;

import com.unimatelk.domain.MatchRequest;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MatchRequestTransactionsTest {
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private final MatchRequestTransactions transactions = new MatchRequestTransactions(manager);

    @Test
    void rollsBackTheWholeOperationBeforeStartingAnotherAttempt() {
        var first = new SimpleTransactionStatus();
        var second = new SimpleTransactionStatus();
        when(manager.getTransaction(any())).thenReturn(first, second);
        var req = mock(MatchRequest.class);
        var calls = new AtomicInteger();

        assertSame(req, transactions.run(() -> {
            if (calls.incrementAndGet() == 1) throw deadlock();
            return req;
        }));
        assertEquals(2, calls.get());
        var order = inOrder(manager);
        order.verify(manager).getTransaction(any());
        order.verify(manager).rollback(first);
        order.verify(manager).getTransaction(any());
        order.verify(manager).commit(second);
    }

    @Test
    void retriesAnInnoDbDeadlockRaisedDuringCommit() {
        var first = new SimpleTransactionStatus();
        var second = new SimpleTransactionStatus();
        when(manager.getTransaction(any())).thenReturn(first, second);
        doThrow(new TransactionSystemException("Commit failed", deadlock())).when(manager).commit(first);
        var req = mock(MatchRequest.class);
        var calls = new AtomicInteger();

        assertSame(req, transactions.run(() -> {
            calls.incrementAndGet();
            return req;
        }));
        assertEquals(2, calls.get());
        var order = inOrder(manager);
        order.verify(manager).getTransaction(any());
        order.verify(manager).commit(first);
        order.verify(manager).getTransaction(any());
        order.verify(manager).commit(second);
    }

    @Test
    void leavesValidationAuthorizationAndOtherSqlFailuresUnretried() {
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        for (var failure : new RuntimeException[]{
                new AccessDeniedException("Not your request"),
                new IllegalArgumentException("Roommate eligibility failed"),
                new CannotAcquireLockException("Lock timed out", new SQLException("timeout", "HY000", 1205)),
                new CannotAcquireLockException("Other serialization failure", new SQLException("conflict", "40001", 0)),
        }) {
            assertSame(failure, assertThrows(RuntimeException.class, () -> transactions.run(() -> {
                throw failure;
            })));
        }
        verify(manager, times(4)).getTransaction(any());
        verify(manager, times(4)).rollback(any());
        verify(manager, never()).commit(any());
    }

    @Test
    void stopsAfterFourAttemptsAndKeepsTheDriverExceptionOutOfTheResponse() {
        when(manager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        var failure = assertThrows(MatchRequestTransactions.Unavailable.class, () ->
                transactions.run(() -> { throw deadlock(); }));
        assertNull(failure.getCause());
        verify(manager, times(4)).getTransaction(any());
        verify(manager, times(4)).rollback(any());
        verify(manager, never()).commit(any());
    }

    @Test
    void preservesInterruptionAndDoesNotStartAnotherAttempt() {
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        Thread.currentThread().interrupt();
        try {
            assertThrows(MatchRequestTransactions.Unavailable.class,
                    () -> transactions.run(() -> { throw deadlock(); }));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verify(manager).getTransaction(any());
        verify(manager).rollback(any());
    }

    private static CannotAcquireLockException deadlock() {
        return new CannotAcquireLockException("Database operation failed",
                new SQLException("InnoDB deadlock", "40001", 1213));
    }
}

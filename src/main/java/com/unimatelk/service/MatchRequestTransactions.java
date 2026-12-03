package com.unimatelk.service;

import com.unimatelk.domain.MatchRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

@Component
public class MatchRequestTransactions {
    private static final Logger log = LoggerFactory.getLogger(MatchRequestTransactions.class);
    private static final int MAX_ATTEMPTS = 4;

    private final TransactionTemplate transaction;

    public MatchRequestTransactions(PlatformTransactionManager manager) {
        this.transaction = new TransactionTemplate(manager);
    }

    public MatchRequest run(Supplier<MatchRequest> operation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalTransactionStateException("Connection retries require a nontransactional caller");
        }

        for (int attempt = 1; ; attempt++) {
            try {
                // The template owns the commit as well as the operation. It completes cleanup before a retry.
                return transaction.execute(status -> operation.get());
            } catch (RuntimeException failure) {
                if (!isMysqlDeadlock(failure)) throw failure;
                if (attempt == MAX_ATTEMPTS) {
                    log.warn("Connection transaction exhausted {} attempts after MySQL deadlocks", MAX_ATTEMPTS);
                    throw new Unavailable();
                }
                log.info("Retrying connection transaction after MySQL deadlock (attempt {})", attempt + 1);
                pause(attempt);
            }
        }
    }

    private static boolean isMysqlDeadlock(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            // InnoDB rolls back the entire victim transaction for error 1213.
            if (cause instanceof SQLException sql && sql.getErrorCode() == 1213
                    && "40001".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private static void pause(int attempt) {
        long minimumMillis = 10L << (attempt - 1);
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(minimumMillis, minimumMillis * 2));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Unavailable();
        }
    }

    public static final class Unavailable extends RuntimeException {}
}

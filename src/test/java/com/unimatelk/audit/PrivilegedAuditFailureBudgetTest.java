package com.unimatelk.audit;

import com.unimatelk.support.UploadTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static com.unimatelk.audit.AuditEvent.Action.USER_DETAIL_READ;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class PrivilegedAuditFailureBudgetTest {
    private final AtomicLong time = new AtomicLong();
    private final JdbcClient jdbc = mock(JdbcClient.class);
    private final JdbcClient.StatementSpec statement = mock(JdbcClient.StatementSpec.class);
    private PrivilegedAudit audit;

    @BeforeEach
    void setup() {
        Clock clock = mock(Clock.class);
        when(clock.millis()).thenAnswer(call -> time.get());
        when(jdbc.sql(anyString())).thenReturn(statement);
        when(statement.params(any(Object[].class))).thenReturn(statement);
        when(statement.update()).thenReturn(1);
        audit = new PrivilegedAudit(jdbc, new UploadTestSupport.Transactions(), clock);
    }

    @Test
    void allowsThirtyFailedAttemptsPerFixedMinute() {
        for (int i = 0; i < 35; i++) recordDenial();
        verify(statement, times(30)).update();
        time.set(59_999);
        recordDenial();
        verify(statement, times(30)).update();
        time.set(60_000);
        recordDenial();
        verify(statement, times(31)).update();
    }

    @Test
    void concurrentAttemptsDoNotWaitOrConsumeMinuteBudget() throws Exception {
        var insideWrite = new CountDownLatch(1);
        var finishWrite = new CountDownLatch(1);
        doAnswer(call -> {
            insideWrite.countDown();
            assertTrue(finishWrite.await(4, TimeUnit.SECONDS));
            return 1;
        }).when(statement).update();
        try (var workers = Executors.newFixedThreadPool(2)) {
            var held = workers.submit(this::recordDenial);
            try {
                assertTrue(insideWrite.await(3, TimeUnit.SECONDS));
                var competing = workers.submit(this::recordDenial);
                competing.get(1, TimeUnit.SECONDS);
                verify(jdbc, times(1)).sql(anyString());
            } finally {
                finishWrite.countDown();
            }
            held.get(2, TimeUnit.SECONDS);
        }
        for (int i = 0; i < 30; i++) recordDenial();
        verify(statement, times(30)).update();
    }

    private void recordDenial() {
        audit.failed(UUID.randomUUID(), 42L, USER_DETAIL_READ, 43L, 403);
    }
}

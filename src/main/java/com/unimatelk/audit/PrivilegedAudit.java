package com.unimatelk.audit;

import com.unimatelk.recovery.RecoveryLimits;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.Semaphore;

import static com.unimatelk.audit.AuditEvent.*;

@Component
public class PrivilegedAudit {
    static final String CORRELATION = PrivilegedAudit.class.getName() + ".correlation";
    static final String WRITE_FAILED = PrivilegedAudit.class.getName() + ".writeFailed";
    static final String MEDIA_EXCEPTION = PrivilegedAudit.class.getName() + ".mediaException";
    record MediaException(long staffId, long targetId, UUID correlation) {}
    private static final Logger LOG = LoggerFactory.getLogger(PrivilegedAudit.class);
    private final JdbcClient jdbc;
    private final TransactionTemplate independent;
    private final RecoveryLimits failureBudget;
    private final Semaphore failureWriter = new Semaphore(1);

    @Autowired
    public PrivilegedAudit(JdbcClient jdbc, PlatformTransactionManager transactions) {
        this(jdbc, transactions, Clock.systemUTC());
    }

    PrivilegedAudit(JdbcClient jdbc, PlatformTransactionManager transactions, Clock clock) {
        this.jdbc = jdbc;
        failureBudget = new RecoveryLimits(clock, 60_000, 30, 30, 30);
        independent = new TransactionTemplate(transactions);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        independent.setTimeout(2);
    }

    public void mutation(Long staffId, Action action, long targetId, Long subjectId,
                         State from, State to, Reason reason, boolean changed) {
        UUID correlation = correlation();
        try {
            if (!TransactionSynchronizationManager.isActualTransactionActive()
                    || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
                throw new IllegalStateException("Privileged mutation requires a write transaction");
            }
            append(correlation, staffId, action, targetId, subjectId,
                    changed ? Outcome.SUCCESS : Outcome.NO_CHANGE, from, to, reason);
        } catch (RuntimeException failure) {
            throw unavailable(action, correlation);
        }
    }

    /** Record the security decision before looking up the protected reference or opening its file. */
    public void profileMediaException(long staffId, long targetId) {
        HttpServletRequest request = request();
        if (request != null) request.setAttribute(MEDIA_EXCEPTION, new MediaException(staffId, targetId, correlation()));
    }

    public void disclosure(long staffId, Action action, Long targetId) {
        UUID correlation = correlation();
        try {
            independent.executeWithoutResult(status -> append(correlation, staffId, action, targetId,
                    null, Outcome.DISCLOSURE_INITIATED, null, null, null));
        } catch (RuntimeException failure) {
            throw unavailable(action, correlation);
        }
    }

    public void staffVerificationFailure(long accountId, Action action, int status) {
        HttpServletRequest request = request();
        if (request == null || request.getAttribute(WRITE_FAILED) == null) {
            failed(correlation(), accountId, action, accountId, status);
        }
    }

    void failed(UUID correlation, Long staffId, Action action, Long targetId, int status) {
        if (!failureWriter.tryAcquire()) return;
        try {
            if (!failureBudget.admit("privileged-audit", null)) return;
            Reason reason = switch (status) {
                case 400 -> Reason.INVALID_INPUT;
                case 401 -> Reason.AUTHENTICATION_REQUIRED;
                case 403 -> Reason.ACCESS_DENIED;
                case 404 -> Reason.NOT_FOUND;
                case 409 -> Reason.CONFLICT;
                default -> Reason.OPERATION_FAILED;
            };
            Outcome outcome = status >= 500 ? Outcome.FAILED : Outcome.DENIED;
            independent.executeWithoutResult(transaction -> append(correlation, staffId, action, targetId,
                    null, outcome, null, null, reason));
        } catch (RuntimeException failure) {
            LOG.warn("Privileged audit attempt could not be recorded, action={}, correlation={}", action, correlation);
        } finally {
            failureWriter.release();
        }
    }

    private void append(UUID correlation, Long staffId, Action action, Long targetId,
                        Long subjectId, Outcome outcome, State from, State to, Reason reason) {
        int rows = jdbc.sql("""
                INSERT INTO privileged_audit_event
                    (event_id, correlation_id, actor_kind, actor_id, target_kind, target_id,
                     subject_account_id, action, outcome, from_state, to_state, reason_code)
                VALUES (UUID_TO_BIN(?), UUID_TO_BIN(?), ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(UUID.randomUUID().toString(), correlation.toString(),
                        (staffId == null ? ActorKind.SYSTEM : ActorKind.STAFF).name(), staffId,
                        action.target.name(), targetId, subjectId, action.name(), outcome.name(),
                        code(from), code(to), code(reason)).update();
        if (rows != 1) throw new IllegalStateException("Privileged audit insert did not record one row");
    }

    private static String code(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static UUID correlation() {
        HttpServletRequest request = request();
        if (request == null) return UUID.randomUUID();
        if (request.getAttribute(CORRELATION) instanceof UUID existing) return existing;
        UUID id = UUID.randomUUID();
        request.setAttribute(CORRELATION, id);
        return id;
    }

    private static HttpServletRequest request() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes servlet
                ? servlet.getRequest() : null;
    }

    private static ResponseStatusException unavailable(Action action, UUID correlation) {
        HttpServletRequest request = request();
        if (request != null) request.setAttribute(WRITE_FAILED, Boolean.TRUE);
        LOG.warn("Required privileged audit unavailable, action={}, correlation={}", action, correlation);
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Privileged audit is temporarily unavailable.");
    }
}

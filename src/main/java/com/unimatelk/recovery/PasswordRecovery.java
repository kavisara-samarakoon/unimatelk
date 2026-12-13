package com.unimatelk.recovery;

import com.unimatelk.security.SignInEmail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;

public class PasswordRecovery {
    private static final Logger LOG = LoggerFactory.getLogger(PasswordRecovery.class);
    private final Clock clock;
    private final RecoveryTokens tokens;
    private final RecoveryMailer mailer;
    private final URI origin;
    private final Executor executor;
    private final RecoveryLimits requestLimits;
    private final RecoveryLimits resetLimits;
    private final RecoveryCutover cutover;
    private final Semaphore resetWorkers = new Semaphore(2);

    PasswordRecovery(Clock clock, RecoveryTokens tokens, RecoveryMailer mailer, URI origin,
                     Executor executor, RecoveryLimits requestLimits, RecoveryLimits resetLimits) {
        this(clock, tokens, mailer, origin, executor, requestLimits, resetLimits, null);
    }

    PasswordRecovery(Clock clock, RecoveryTokens tokens, RecoveryMailer mailer, URI origin, Executor executor,
                     RecoveryLimits requestLimits, RecoveryLimits resetLimits, RecoveryCutover cutover) {
        this.clock = clock;
        this.tokens = tokens;
        this.mailer = mailer;
        this.origin = origin;
        this.executor = executor;
        this.requestLimits = requestLimits;
        this.resetLimits = resetLimits;
        this.cutover = cutover;
    }

    public void request(String email, String remoteAddress, boolean modern) {
        var requestedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        String normalized = SignInEmail.normalize(email);
        if (normalized == null || !requestLimits.admit(remoteAddress, RecoveryTokens.digest(normalized))) return;
        try {
            Boolean generation = cutover == null ? null : cutover.active();
            Long closureEpoch = Boolean.TRUE.equals(generation) ? tokens.closureEpoch() : null;
            executor.execute(() -> deliver(normalized, requestedAt, modern, generation, closureEpoch));
        } catch (RejectedExecutionException full) {
            // The bounded queue sheds work without disclosing anything about the account.
        } catch (RuntimeException unavailable) {
            LOG.warn("Password recovery admission unavailable");
        }
    }

    private void deliver(String email, Instant requestedAt, boolean modern, Boolean generation, Long closureEpoch) {
        try {
            var delivery = generation == null ? tokens.issue(email, requestedAt)
                    : closureEpoch != null ? tokens.issue(email, requestedAt, generation, closureEpoch)
                    : tokens.issue(email, requestedAt, generation);
            if (delivery.isPresent()) {
                var message = delivery.get();
                String path = modern ? "/welcome/reset-password" : "/reset.html";
                mailer.send(message.email(), origin.resolve(path + "#token=" + message.token()));
            }
        } catch (Exception failure) {
            // SMTP exceptions can contain recipient addresses and message content.
            LOG.warn("Password recovery delivery failed");
        }
    }

    public long reset(String token, String password, String remoteAddress) {
        if (!resetLimits.admit(remoteAddress, null) || !resetWorkers.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Try again later.");
        }
        try {
            return tokens.consume(token, password);
        } catch (ResponseStatusException invalid) {
            throw invalid;
        } catch (RuntimeException failure) {
            // Do not propagate persistence diagnostics from writes containing credentials.
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Password reset is temporarily unavailable.");
        } finally {
            resetWorkers.release();
        }
    }
}

package com.unimatelk.recovery;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

public class PasswordRecovery {
    private static final Logger LOG = LoggerFactory.getLogger(PasswordRecovery.class);
    private final Clock clock;
    private final RecoveryTokens tokens;
    private final RecoveryMailer mailer;
    private final URI origin;
    private final Executor executor;
    private final RecoveryLimits requestLimits;
    private final RecoveryLimits resetLimits;

    PasswordRecovery(Clock clock, RecoveryTokens tokens, RecoveryMailer mailer, URI origin,
                     Executor executor, RecoveryLimits requestLimits, RecoveryLimits resetLimits) {
        this.clock = clock;
        this.tokens = tokens;
        this.mailer = mailer;
        this.origin = origin;
        this.executor = executor;
        this.requestLimits = requestLimits;
        this.resetLimits = resetLimits;
    }

    public void request(String email, String remoteAddress, boolean modern) {
        var requestedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        String normalized = email.strip().toLowerCase(Locale.ROOT);
        if (!requestLimits.admit(remoteAddress, RecoveryTokens.digest(normalized))) return;
        try {
            executor.execute(() -> deliver(normalized, requestedAt, modern));
        } catch (RejectedExecutionException full) {
            // The bounded queue sheds work without disclosing anything about the account.
        }
    }

    private void deliver(String email, Instant requestedAt, boolean modern) {
        try {
            var delivery = tokens.issue(email, requestedAt);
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
        if (!resetLimits.admit(remoteAddress, null)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Try again later.");
        }
        try {
            return tokens.consume(token, password);
        } catch (ResponseStatusException invalid) {
            throw invalid;
        } catch (RuntimeException failure) {
            // Do not propagate persistence diagnostics from writes containing credentials.
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Password reset is temporarily unavailable.");
        }
    }
}

package com.unimatelk.identity;

import com.unimatelk.recovery.RecoveryConfiguration;
import com.unimatelk.security.LocalPasswordPolicy;
import com.unimatelk.security.SignInEmail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.util.HexFormat;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

@Service
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class EmailVerification {
    private static final Logger LOG = LoggerFactory.getLogger(EmailVerification.class);
    private final IdentityAttempts attempts;
    private final VerificationStore tokens;
    private final VerificationMailer mailer;
    private final Executor executor;
    private final URI origin;

    EmailVerification(IdentityAttempts attempts, VerificationStore tokens, VerificationMailer mailer,
                      @Qualifier("verificationExecutor") Executor executor, Environment environment) {
        this.attempts = attempts;
        this.tokens = tokens;
        this.mailer = mailer;
        this.executor = executor;
        this.origin = RecoveryConfiguration.trustedOrigin(environment.getProperty("app.identity.base-url", ""));
    }

    public void startEnrollment(String rawEmail, String source) {
        request(SignInEmail.normalize(rawEmail), source, VerificationStore.Purpose.ENROLL);
    }

    void request(String email, String source, VerificationStore.Purpose purpose) {
        if (email == null || !attempts.mail.admit(source, email)) return;
        try {
            long generation = tokens.issuanceGeneration();
            executor.execute(() -> deliver(email, purpose, generation));
        } catch (RejectedExecutionException full) {
            // No challenge is issued when queue admission fails.
        } catch (RuntimeException unavailable) {
            LOG.warn("Email verification admission unavailable");
        }
    }

    private void deliver(String email, VerificationStore.Purpose purpose, long generation) {
        try {
            var issued = tokens.issue(email, purpose, generation);
            if (issued.isEmpty()) return;
            var delivery = issued.get();
            String path = purpose == VerificationStore.Purpose.ENROLL ? "/welcome/verify-email" : "/welcome/migrate-account";
            URI link = origin.resolve(path + "#token=" + delivery.token());
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    mailer.send(email, link);
                    return;
                } catch (VerificationMailer.NeverSubmitted unsent) {
                    if (attempt == 1) tokens.releaseUnsubmitted(delivery);
                }
            }
        } catch (Exception failed) {
            // Preserve the slot unless every attempt is known to have stopped before submission.
            LOG.warn("Email verification delivery did not complete");
        }
    }

    public void enroll(String token, String name, String password, String source) {
        checkRedemption(token, source);
        if (name == null || name.isBlank() || name.strip().length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A name of up to 200 characters is required.");
        }
        LocalPasswordPolicy.requireNewPassword(password);
        String hash = attempts.proofWork(() -> attempts.encode(password));
        try {
            tokens.enroll(token, name.strip(), hash);
        } catch (DataIntegrityViolationException concurrentIdentity) {
            throw VerificationStore.invalid();
        }
    }

    void checkRedemption(String token, String source) {
        boolean valid = VerificationTokens.valid(token);
        String key = valid ? HexFormat.of().formatHex(VerificationTokens.digest(token)) : null;
        if (!attempts.redemption.admit(source, key)) throw IdentityAttempts.limited();
        if (!valid) throw VerificationStore.invalid();
    }
}

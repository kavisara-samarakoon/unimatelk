package com.unimatelk.identity;

import com.unimatelk.domain.AppUser;
import com.unimatelk.recovery.RecoveryConfiguration;
import com.unimatelk.recovery.RecoveryLimits;
import com.unimatelk.service.CurrentUserService;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.io.Serializable;
import java.net.URI;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

@Service
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class DeletionMailboxProof {
    private static final String ATTRIBUTE = DeletionMailboxProof.class.getName();
    private static final String PREFIX = "dc1.";
    private static final Logger LOG = LoggerFactory.getLogger(DeletionMailboxProof.class);
    private final CurrentUserService current;
    private final AccountSecurity accounts;
    private final VerificationMailer mailer;
    private final Executor executor;
    private final URI origin;
    private final RecoveryLimits issuance;
    private final RecoveryLimits confirmation;
    private final Clock clock;
    private final Duration lifetime = Duration.ofMinutes(10);

    DeletionMailboxProof(CurrentUserService current, AccountSecurity accounts, VerificationMailer mailer,
                         @Qualifier("accountDeletionExecutor") Executor executor,
                         @Qualifier("accountDeletionClock") Clock clock, Environment env) {
        this.current = current;
        this.accounts = accounts;
        this.mailer = mailer;
        this.executor = executor;
        this.clock = clock;
        origin = RecoveryConfiguration.trustedOrigin(env.getProperty("app.identity.base-url", ""));
        long window = Duration.ofSeconds(VerificationConfiguration.setting(env, "rate-window-seconds", 600, 3600)).toMillis();
        issuance = new RecoveryLimits(clock, window, 120, 12, 4, 4);
        confirmation = new RecoveryLimits(clock, window, 120, 18, 8, 8);
    }

    @Transactional(timeout = 5)
    public void request(Authentication auth, String source, HttpSession session, String acknowledgement) {
        AccountClosure.acknowledge(acknowledgement);
        var evidence = current.evidence(auth);
        AccountClosure.requireProvider("GOOGLE", evidence.provider());
        var account = accounts.lockStudent(evidence);
        Instant now = clock.instant();
        var previous = session.getAttribute(ATTRIBUTE);
        if (previous instanceof Proof proof && now.isBefore(proof.issuedAt().plusSeconds(60))) throw IdentityAttempts.limited();
        if (!issuance.admit(source, account.getSignInEmail(), account.getId())) throw IdentityAttempts.limited();

        String token = PREFIX + VerificationTokens.create();
        var proof = new Proof(account.getId(), account.getSignInEmail(), account.getGoogleIssuer(), account.getGoogleSubject(),
                account.getCredentialVersion(), session.getId(), now, VerificationTokens.digest(token));
        session.setAttribute(ATTRIBUTE, proof);
        try {
            executor.execute(() -> send(auth, session, proof, token));
        } catch (RejectedExecutionException full) {
            if (previous == null) session.removeAttribute(ATTRIBUTE);
            else session.setAttribute(ATTRIBUTE, previous);
            throw IdentityAttempts.limited();
        }
    }

    private void send(Authentication auth, HttpSession session, Proof proof, String token) {
        try {
            if (session.getAttribute(ATTRIBUTE) != proof) return;
            var account = current.requireUser(auth);
            if (!matches(session, proof, account)) return;
            var link = origin.resolve("/welcome/confirm-account-deletion#token=" + token);
            try {
                mailer.sendDeletionLink(proof.email(), link);
            } catch (VerificationMailer.NeverSubmitted unsent) {
                if (session.getAttribute(ATTRIBUTE) == proof && matches(session, proof, current.requireUser(auth))) {
                    mailer.sendDeletionLink(proof.email(), link);
                }
            }
        } catch (Exception failed) {
            LOG.warn("Account-deletion mail delivery could not be confirmed");
        }
    }

    public Check confirmation(Authentication auth, String source, HttpSession session, String token) {
        var evidence = current.evidence(auth);
        if (!confirmation.admit(source, null, evidence.accountId())) throw IdentityAttempts.limited();
        if (token == null || token.length() != 47 || !token.startsWith(PREFIX)
                || !VerificationTokens.valid(token.substring(PREFIX.length()))) throw invalid();
        byte[] digest = VerificationTokens.digest(token);
        return account -> {
            Object pending;
            try {
                pending = session.getAttribute(ATTRIBUTE);
            } catch (IllegalStateException signedOut) {
                throw invalid();
            }
            if (!(pending instanceof Proof proof) || !matches(session, proof, account)
                    || !MessageDigest.isEqual(digest, proof.digest())) throw invalid();
        };
    }

    private boolean matches(HttpSession session, Proof proof, AppUser account) {
        return proof.accountId() == account.getId() && proof.sessionId().equals(session.getId())
                && proof.version() == account.getCredentialVersion() && accounts.eligible(account)
                && proof.email().equals(account.getSignInEmail()) && account.isEmailVerified()
                && proof.issuer().equals(account.getGoogleIssuer()) && proof.subject().equals(account.getGoogleSubject())
                && clock.instant().isBefore(proof.issuedAt().plus(lifetime));
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid or expired deletion link.");
    }

    @FunctionalInterface public interface Check { void verify(AppUser account); }

    private record Proof(long accountId, String email, String issuer, String subject, long version, String sessionId,
                         Instant issuedAt, byte[] digest) implements Serializable {
        @Override public String toString() { return "Account-deletion mailbox proof"; }
    }
}

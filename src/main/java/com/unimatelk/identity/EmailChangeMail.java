package com.unimatelk.identity;

import com.unimatelk.recovery.RecoveryConfiguration;
import com.unimatelk.recovery.RecoveryLimits;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static com.unimatelk.identity.VerificationConfiguration.setting;

@Component
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
class EmailChangeMail {
    private static final Logger LOG = LoggerFactory.getLogger(EmailChangeMail.class);
    private final VerificationMailer mailer;
    private final EmailChangeIntents intents;
    private final Executor executor;
    private final URI origin;
    private final RecoveryLimits links;
    private final RecoveryLimits notices;
    private final boolean durableNotices;

    EmailChangeMail(VerificationMailer mailer, EmailChangeIntents intents,
                    @Qualifier("emailChangeExecutor") Executor executor, Environment env) {
        this.mailer = mailer;
        this.intents = intents;
        this.executor = executor;
        origin = RecoveryConfiguration.trustedOrigin(env.getProperty("app.identity.base-url", ""));
        links = limits(env, "email-change-link");
        notices = limits(env, "email-change-notice");
        durableNotices = env.getProperty("app.security-notice.enabled", Boolean.class, false);
    }

    void admitLink(String source, String destination, long accountId) {
        if (!links.admit(source, destination, accountId)) throw IdentityAttempts.limited();
    }

    private static RecoveryLimits limits(Environment env, String prefix) {
        return new RecoveryLimits(Clock.systemUTC(),
                Duration.ofSeconds(setting(env, "rate-window-seconds", 600, 3600)).toMillis(),
                setting(env, prefix + "-global", 120, 10_000), setting(env, prefix + "-source", 12, 1_000),
                setting(env, prefix + "-destination", 4, 1_000), setting(env, prefix + "-account", 6, 1_000));
    }

    @TransactionalEventListener
    void afterLinkCommit(Link event) {
        queue(() -> {
            if (intents.deliverable(event.accountId(), VerificationTokens.digest(event.token()))) {
                var link = origin.resolve("/welcome/confirm-email-change#token=" + event.token());
                retryUnsubmitted(() -> mailer.sendEmailChangeLink(event.destination(), link));
            }
        });
    }

    @TransactionalEventListener
    void afterChangeCommit(Notice event) {
        if (durableNotices) return;
        if (!notices.admit(event.source(), event.destination(), event.accountId())) {
            LOG.warn("Email-change security notification was not admitted");
            return;
        }
        queue(() -> retryUnsubmitted(() -> mailer.sendEmailChangeNotice(event.destination())));
    }

    private void queue(Delivery delivery) {
        try {
            executor.execute(() -> {
                try {
                    delivery.send();
                } catch (Exception failed) {
                    // SMTP exceptions can include the recipient, message or link.
                    LOG.warn("Email-change mail delivery could not be confirmed");
                }
            });
        } catch (RejectedExecutionException full) {
            LOG.warn("Email-change mail was not queued");
        }
    }

    private static void retryUnsubmitted(Delivery delivery) throws Exception {
        try {
            delivery.send();
        } catch (VerificationMailer.NeverSubmitted unsent) {
            delivery.send();
        }
    }

    @FunctionalInterface private interface Delivery { void send() throws Exception; }

    record Link(long accountId, String destination, String token) {
        @Override public String toString() { return "Email-change verification delivery"; }
    }

    record Notice(long accountId, String source, String destination) {
        @Override public String toString() { return "Email-change security notification"; }
    }
}

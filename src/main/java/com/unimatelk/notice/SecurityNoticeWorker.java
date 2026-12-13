package com.unimatelk.notice;

import com.unimatelk.identity.VerificationMailer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.security.GeneralSecurityException;

import static com.unimatelk.notice.NoticeOutbox.Result;
import static com.unimatelk.notice.NoticeOutbox.State;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.security-notice.enabled", havingValue = "true")
class SecurityNoticeWorker {
    private static final Logger LOG = LoggerFactory.getLogger(SecurityNoticeWorker.class);
    private static final int MAX_ATTEMPTS = 4;
    private final NoticeCipher cipher;
    private final NoticeOutbox outbox;
    private final VerificationMailer mailer;

    SecurityNoticeWorker(NoticeCipher cipher, NoticeOutbox outbox, VerificationMailer mailer) {
        this.cipher = cipher;
        this.outbox = outbox;
        this.mailer = mailer;
    }

    @Bean
    static ThreadPoolTaskScheduler securityNoticeScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.setThreadNamePrefix("security-notice-");
        return scheduler;
    }

    @Scheduled(fixedDelay = 2000, scheduler = "securityNoticeScheduler")
    void poll() {
        try {
            outbox.maintain();
            outbox.claim().ifPresent(this::deliver);
        } catch (RuntimeException failure) {
            // Driver errors can include rendered parameters.
            LOG.warn("Security notice processing could not be completed");
        }
    }

    private void deliver(NoticeOutbox.Claim claim) {
        String recipient;
        try {
            recipient = cipher.open(claim.keyVersion(), claim.id(), claim.sealed());
        } catch (GeneralSecurityException failure) {
            outbox.complete(claim, State.FAILED, Result.DESTINATION_UNAVAILABLE);
            return;
        }
        if (!outbox.begin(claim)) return;
        var outcome = mailer.submitSecurityNotice(recipient, claim.template().subject, claim.template().body);
        switch (outcome) {
            case ACCEPTED -> outbox.complete(claim, State.ACCEPTED, Result.SMTP_ACCEPTED);
            case REFUSED -> outbox.complete(claim, State.FAILED, Result.SMTP_REFUSED);
            case UNCERTAIN -> outbox.complete(claim, State.UNCERTAIN, Result.SUBMISSION_UNKNOWN);
            case RETRYABLE -> {
                if (claim.previousAttempts() + 1 >= MAX_ATTEMPTS) {
                    outbox.complete(claim, State.FAILED, Result.RETRIES_EXHAUSTED);
                } else {
                    outbox.retry(claim);
                }
            }
        }
    }
}

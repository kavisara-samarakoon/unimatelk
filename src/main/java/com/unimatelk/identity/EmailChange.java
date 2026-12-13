package com.unimatelk.identity;

import com.unimatelk.domain.AppUser;
import com.unimatelk.notice.SecurityNotice;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.AccountRevocation;
import com.unimatelk.security.SignInEmail;
import com.unimatelk.service.CurrentUserService;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Service
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class EmailChange {
    private final CurrentUserService current;
    private final AccountSecurity accounts;
    private final AppUserRepository users;
    private final EmailChangeIntents intents;
    private final IdentityAttempts attempts;
    private final EmailChangeMail mail;
    private final ApplicationEventPublisher events;
    private final IdentityRegistrationLock registration;
    private final ReenrollmentHolds holds;

    EmailChange(CurrentUserService current, AccountSecurity accounts, AppUserRepository users,
                EmailChangeIntents intents, IdentityAttempts attempts, EmailChangeMail mail, ApplicationEventPublisher events,
                IdentityRegistrationLock registration, ReenrollmentHolds holds) {
        this.current = current;
        this.accounts = accounts;
        this.users = users;
        this.intents = intents;
        this.attempts = attempts;
        this.mail = mail;
        this.events = events;
        this.registration = registration;
        this.holds = holds;
    }

    public Settings settings(Authentication auth) {
        var account = current.requireUser(auth);
        if (!"LOCAL".equals(account.getAuthProvider()) || !accounts.eligible(account)) {
            return new Settings(account.getSignInEmail(), account.isEmailVerified(), false, null, null);
        }
        return settings(account, intents.find(account.getId()).orElse(null), intents.now());
    }

    @Transactional(timeout = 5)
    public Settings request(Authentication auth, String source, String rawEmail, String password) {
        String newEmail = SignInEmail.normalize(rawEmail);
        if (newEmail == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a supported email address.");
        return issue(auth, source, newEmail, password, null);
    }

    @Transactional(timeout = 5)
    public Settings resend(Authentication auth, String source, Instant issuedAt, String password) {
        if (issuedAt == null) throw invalid();
        return issue(auth, source, null, password, issuedAt);
    }

    private Settings issue(Authentication auth, String source, String newEmail, String password, Instant expected) {
        var evidence = current.evidence(auth);
        requireLocal(evidence.provider());
        attempts.admitProof(source, Long.toString(evidence.accountId()));
        return attempts.proofWork(() -> {
            registration.lock();
            var account = accounts.lockStudent(evidence);
            var prior = intents.lock(account.getId()).orElse(null);
            String destination = expected == null ? newEmail
                    : requirePending(account, prior, intents.now(), expected).newEmail();
            if (account.getSignInEmail().equals(destination)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a different email address.");
            }
            verifyPassword(password, account);
            var now = intents.now();
            if (expected != null) requirePending(account, prior, now, expected);
            if (prior != null && now.isBefore(prior.retryAt())) throw IdentityAttempts.limited();
            if (users.findBySignInEmail(destination).isPresent() || users.findByEmail(destination).isPresent()) {
                throw unavailable();
            }
            if (holds.blocks(destination, null) || holds.blocks(account.getSignInEmail(), null)) throw unavailable();
            mail.admitLink(source, destination, account.getId());
            String token = VerificationTokens.createEmailChange();
            var next = new EmailChangeIntents.Intent(account.getSignInEmail(), destination, account.getCredentialVersion(),
                    account.persistedRowVersion(), VerificationTokens.digest(token), now, now.plus(24, ChronoUnit.HOURS), null, null);
            intents.issue(account.getId(), next, prior != null);
            if (expected == null) {
                events.publishEvent(new SecurityNotice(SecurityNotice.Template.EMAIL_CHANGE_STARTED, account.getId(),
                        next.issuedAt().toString(), account.getSignInEmail()));
            }
            events.publishEvent(new EmailChangeMail.Link(account.getId(), destination, token));
            return settings(account, next, now);
        });
    }

    @Transactional(timeout = 5)
    public Settings cancel(Authentication auth, Instant issuedAt) {
        if (issuedAt == null) throw invalid();
        var evidence = current.evidence(auth);
        requireLocal(evidence.provider());
        var account = accounts.lockStudent(evidence);
        var intent = intents.lock(account.getId()).orElse(null);
        var now = intents.now();
        requirePending(account, intent, now, issuedAt);
        intents.cancel(account.getId(), now);
        return new Settings(account.getSignInEmail(), true, true, null, retryAt(intent, now));
    }

    @Transactional(timeout = 5)
    public void confirm(Authentication auth, String source, String token, String password) {
        var evidence = current.evidence(auth);
        requireLocal(evidence.provider());
        if (!VerificationTokens.validEmailChange(token)) throw invalid();
        attempts.admitProof(source, Long.toString(evidence.accountId()));
        attempts.proofWork(() -> {
            registration.lock();
            var account = accounts.lockStudent(evidence);
            var intent = requirePending(account, intents.lock(account.getId()).orElse(null), intents.now(), null);
            if (!MessageDigest.isEqual(VerificationTokens.digest(token), intent.digest())) throw invalid();
            verifyPassword(password, account);
            var now = intents.now();
            requirePending(account, intent, now, null);
            if (holds.blocks(intent.newEmail(), null) || holds.blocks(intent.oldEmail(), null)) throw unavailable();

            account.changeVerifiedEmail(intent.newEmail(), now);
            try {
                users.flush();
            } catch (DataIntegrityViolationException conflict) {
                if (duplicateEmail(conflict)) throw unavailable();
                throw conflict;
            }
            intents.consume(account.getId(), now);
            String version = Long.toString(account.getCredentialVersion());
            events.publishEvent(new SecurityNotice(SecurityNotice.Template.EMAIL_CHANGE_PREVIOUS, account.getId(), version, intent.oldEmail()));
            events.publishEvent(new SecurityNotice(SecurityNotice.Template.EMAIL_CHANGE_REPLACEMENT, account.getId(), version, intent.newEmail()));
            events.publishEvent(AccountRevocation.of(account));
            events.publishEvent(new EmailChangeMail.Notice(account.getId(), source, intent.oldEmail()));
            return null;
        });
    }

    private void verifyPassword(String password, AppUser account) {
        if (!attempts.matches(password, account.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Current password is incorrect.");
        }
    }

    private static boolean duplicateEmail(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException violation && violation.getErrorCode() == 1062) {
                String key = violation.getConstraintName();
                return key != null && (key.equals("uk_users_email") || key.endsWith(".uk_users_email")
                        || key.equals("uk_users_sign_in_email") || key.endsWith(".uk_users_sign_in_email"));
            }
        }
        return false;
    }

    private static Settings settings(AppUser account, EmailChangeIntents.Intent intent, Instant now) {
        var pending = intent != null && intent.pendingFor(account, now)
                ? new Pending(intent.newEmail(), intent.issuedAt(), intent.expiresAt()) : null;
        return new Settings(account.getSignInEmail(), true, true, pending, retryAt(intent, now));
    }

    private static Instant retryAt(EmailChangeIntents.Intent intent, Instant now) {
        return intent != null && intent.retryAt().isAfter(now) ? intent.retryAt() : null;
    }

    private static EmailChangeIntents.Intent requirePending(AppUser account, EmailChangeIntents.Intent intent,
                                                            Instant now, Instant expected) {
        if (intent == null || !intent.pendingFor(account, now) || expected != null && !expected.equals(intent.issuedAt())) {
            throw invalid();
        }
        return intent;
    }

    private static void requireLocal(String provider) {
        if (!"LOCAL".equals(provider)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Local student account required.");
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid, expired or incomplete verification.");
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "This email address is unavailable.");
    }

    public record Pending(String newEmail, Instant issuedAt, Instant expiresAt) {}
    public record Settings(String currentEmail, boolean verified, boolean changeAvailable, Pending pending, Instant retryAt) {}
}

package com.unimatelk.identity;

import com.unimatelk.domain.AppUser;
import com.unimatelk.notice.SecurityNotice;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.AccountEvidence;
import com.unimatelk.security.AccountRevocation;
import com.unimatelk.security.LocalPasswordPolicy;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Service
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class AccountSecurity {
    private final CurrentUserService current;
    private final AppUserRepository users;
    private final AdminAuthorization admins;
    private final IdentityAttempts attempts;
    private final ApplicationEventPublisher events;

    AccountSecurity(CurrentUserService current, AppUserRepository users, AdminAuthorization admins,
                    IdentityAttempts attempts, ApplicationEventPublisher events) {
        this.current = current;
        this.users = users;
        this.admins = admins;
        this.attempts = attempts;
        this.events = events;
    }

    public boolean eligible(AppUser account) {
        return "STUDENT".equals(account.getRole()) && !admins.isApprovedAccountId(account.getId());
    }

    @Transactional(timeout = 5)
    public void changePassword(Authentication auth, String source, String password, String replacement, String confirmation) {
        var evidence = current.evidence(auth);
        if (!"LOCAL".equals(evidence.provider())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A local password is required.");
        }
        LocalPasswordPolicy.requireNewPassword(replacement);
        if (!replacement.equals(confirmation)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Passwords do not match.");
        }
        attempts.admitProof(source, Long.toString(evidence.accountId()));
        attempts.proofWork(() -> {
            var account = lockStudent(evidence);
            if (!attempts.matches(password, account.getPasswordHash())) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Current password is incorrect.");
            }
            if (replacement.equals(password) || attempts.matches(replacement, account.getPasswordHash())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Choose a different password.");
            }
            account.replacePassword(attempts.encode(replacement), Instant.now().truncatedTo(ChronoUnit.MILLIS));
            SecurityNotice.publish(events, SecurityNotice.Template.PASSWORD_CHANGED, account);
            events.publishEvent(AccountRevocation.of(account));
            return null;
        });
    }

    @Transactional(timeout = 5)
    public void signOutAll(Authentication auth) {
        var account = lockStudent(current.evidence(auth));
        account.revokeCredentials();
        SecurityNotice.publish(events, SecurityNotice.Template.SESSIONS_REVOKED, account);
        events.publishEvent(AccountRevocation.of(account));
    }

    AppUser lockStudent(AccountEvidence evidence) {
        var account = users.lockById(evidence.accountId()).orElseThrow(AccountEvidence::unauthorized);
        evidence.check(account);
        if (!eligible(account)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Student account required.");
        return account;
    }
}

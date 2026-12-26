package com.unimatelk.service;

import com.unimatelk.audit.PrivilegedAudit;
import com.unimatelk.notice.SecurityNotice;
import com.unimatelk.notification.InboxEvent;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.AccountRevocation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import org.springframework.security.core.Authentication;

import static com.unimatelk.audit.AuditEvent.*;

@Service
public class AdminService {

    private final AppUserRepository userRepo;
    @Autowired private ApplicationEventPublisher events;

    private final PrivilegedAudit audit;

    public AdminService(AppUserRepository userRepo, PrivilegedAudit audit) {
        this.userRepo = userRepo;
        this.audit = audit;
    }

    public void lockResolutionAccounts(AdminAuthorization authorization, Authentication auth, long target) {
        authorization.requireWriteTarget(auth, target, userRepo);
    }

    /**
     * Apply moderation action to a user.
     * Supported actions: NO_ACTION, TEMP_BLOCK, TEMP_BLOCKED, BAN, UNBLOCK.
     */
    @Transactional
    public void applyModerationAction(long staffId, Long userId, Reason decision) {
        if (userId == null) return;
        String targetStatus = switch (decision) {
            case TEMP_BLOCK -> "TEMP_BLOCKED";
            case BAN -> "BANNED";
            case UNBLOCK -> "ACTIVE";
            case NO_ACTION -> null;
            default -> throw new IllegalArgumentException("Unsupported moderation decision");
        };

        if (targetStatus == null) return;
        var locked = userRepo.lockAccountState(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        AdminAuthorization.requireStatusAuthority(staffId, userId, locked.getRole());
        String from = locked.getStatus();
        if ("DELETED".equals(from)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Account is closed");
        }
        boolean changed = !targetStatus.equals(from);
        long previous = locked.getCredentialVersion();
        if (changed) {
            long next = Math.incrementExact(previous);
            if (userRepo.changeLockedStatus(userId, from, previous, targetStatus, next) != 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Account status changed");
            }
            var verified = locked.getEmailVerified();
            SecurityNotice.status(events, userId, next, from, targetStatus,
                    verified != null && verified.intValue() != 0 ? locked.getEmail() : null);
            InboxEvent.status(events, userId, next, from, targetStatus);
            events.publishEvent(new AccountRevocation(userId, next));
        }
        audit.mutation(staffId, Action.ACCOUNT_STATUS_CHANGE, userId, null,
                State.known(from), State.known(targetStatus), decision, changed);
    }
}

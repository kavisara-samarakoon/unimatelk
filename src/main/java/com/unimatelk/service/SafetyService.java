package com.unimatelk.service;

import com.unimatelk.audit.PrivilegedAudit;
import com.unimatelk.config.AppProps;
import com.unimatelk.domain.*;
import com.unimatelk.notice.SecurityNotice;
import com.unimatelk.notification.InboxEvent;
import com.unimatelk.repo.*;
import com.unimatelk.security.AccountRevocation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static com.unimatelk.audit.AuditEvent.*;

@Service
public class SafetyService {
    private static final int MAX_REASON_LENGTH = 500;
    private static final int MAX_DETAILS_LENGTH = 4000;

    private final AppUserRepository userRepo;
    private final BlockRepository blockRepo;
    private final ReportRepository reportRepo;
    private final ModerationCaseRepository caseRepo;
    private final AppProps props;
    private final UserPairLocks pairs;
    private final PrivilegedAudit audit;
    @Autowired private ApplicationEventPublisher events;
    @Autowired(required = false) private SubmissionLimits limits;

    public SafetyService(AppUserRepository userRepo, BlockRepository blockRepo, ReportRepository reportRepo, ModerationCaseRepository caseRepo, AppProps props, UserPairLocks pairs, PrivilegedAudit audit) {
        this.userRepo = userRepo;
        this.blockRepo = blockRepo;
        this.reportRepo = reportRepo;
        this.caseRepo = caseRepo;
        this.props = props;
        this.pairs = pairs;
        this.audit = audit;
    }

    public record ChatVisibilityChanged(long actorId, long peerId) {}

    @Transactional
    public Block block(AppUser blocker, Long blockedUserId) {
        if (blockedUserId == null) throw new IllegalArgumentException("User id is required");
        if (blocker.getId().equals(blockedUserId)) throw new IllegalArgumentException("You cannot block yourself");

        var pair = lockActors(blocker, blockedUserId);
        AppUser blocked = pair.second().user();
        if (blockRepo.lockDirected(blocker.getId(), blockedUserId).isPresent()) {
            throw new IllegalArgumentException("Already blocked");
        }

        Block b = new Block();
        b.setBlocker(pair.first().user());
        b.setBlocked(blocked);
        b.setCreatedAt(Instant.now());
        Block saved = blockRepo.save(b);
        events.publishEvent(new ChatVisibilityChanged(blocker.getId(), blockedUserId));
        return saved;
    }

    @Transactional
    public void unblock(AppUser blocker, Long blockedUserId) {
        if (blockedUserId == null) throw new IllegalArgumentException("User id is required");
        lockActors(blocker, blockedUserId);
        blockRepo.lockDirected(blocker.getId(), blockedUserId).ifPresent(block -> {
            blockRepo.delete(block);
            events.publishEvent(new ChatVisibilityChanged(blocker.getId(), blockedUserId));
        });
    }

    private UserPairLocks.Pair lockActors(AppUser actor, Long targetUserId) {
        var pair = pairs.lock(actor.getId(), targetUserId);
        if (!pair.first().authorized(actor)) {
            throw new AccessDeniedException("Account is not available");
        }
        if ("DELETED".equals(pair.second().status())) throw new AccessDeniedException("Account is not available");
        return pair;
    }

    public List<Block> myBlocks(AppUser me) {
        return blockRepo.findByBlockerOrderByCreatedAtDescIdDesc(me);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Report report(AppUser reporter, Long reportedUserId, String reason) {
        return report(reporter, reportedUserId, reason, null);
    }

    // The account lock serializes writers for this target. READ COMMITTED avoids a gap lock
    // when two different accounts both need their first moderation case.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Report report(AppUser reporter, Long reportedUserId, String reason, String details) {
        if (reportedUserId == null) throw new IllegalArgumentException("User id is required");
        if (reporter.getId().equals(reportedUserId)) throw new IllegalArgumentException("You cannot report yourself");
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Reason is required");

        String trimmedReason = reason.trim();
        if (trimmedReason.length() > MAX_REASON_LENGTH) {
            throw new IllegalArgumentException("Reason must be at most " + MAX_REASON_LENGTH + " characters");
        }
        String trimmedDetails = details == null || details.isBlank() ? null : details.trim();
        if (trimmedDetails != null && trimmedDetails.length() > MAX_DETAILS_LENGTH) {
            throw new IllegalArgumentException("Details must be at most " + MAX_DETAILS_LENGTH + " characters");
        }

        var pair = lockActors(reporter, reportedUserId);
        AppUser lockedReporter = pair.first().user();
        AppUser reported = pair.second().user();

        if (reportRepo.findByReporterAndReported(lockedReporter, reported).isPresent()) {
            throw new IllegalArgumentException("You already reported this user");
        }
        if (limits != null) limits.report(reporter.getId());

        Report r = new Report();
        r.setReporter(lockedReporter);
        r.setReported(reported);
        r.setReason(trimmedReason);
        r.setDetails(trimmedDetails);
        r.setCreatedAt(Instant.now());
        Report saved = reportRepo.save(r);

        // Auto TEMP_BLOCK if threshold reached within rolling window
        int threshold = props.getReportThreshold();
        int days = props.getReportWindowDays();
        Instant since = Instant.now().minus(days, ChronoUnit.DAYS);
        long count = reportRepo.countReportsSince(reported, since);

        var locked = pair.second();
        if (count >= threshold && locked.active() && "STUDENT".equals(locked.role())) {
            long nextVersion = Math.incrementExact(locked.credentialVersion());
            if (userRepo.changeLockedStatus(reportedUserId, locked.status(), locked.credentialVersion(),
                    "TEMP_BLOCKED", nextVersion) != 1) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Account status changed");
            }
            audit.mutation(null, Action.AUTOMATED_RESTRICTION, reportedUserId, null,
                    State.known(locked.status()), State.TEMP_BLOCKED, Reason.REPORT_THRESHOLD, true);
            var live = locked.state();
            var verified = live == null ? null : live.getEmailVerified();
            SecurityNotice.status(events, reportedUserId, nextVersion, locked.status(), "TEMP_BLOCKED",
                    verified != null && verified.intValue() != 0 ? live.getEmail() : null);
            InboxEvent.status(events, reportedUserId, nextVersion, locked.status(), "TEMP_BLOCKED");
            events.publishEvent(new AccountRevocation(reportedUserId, nextVersion));

            if (caseRepo.lockLatestOpenId(reportedUserId).isEmpty()) {
                ModerationCase c = new ModerationCase();
                c.setReportedUser(reported);
                c.setStatus("OPEN");
                c.setAction("TEMP_BLOCK");
                c.setCreatedAt(Instant.now());
                caseRepo.save(c);
            }
        }

        return saved;
    }
}

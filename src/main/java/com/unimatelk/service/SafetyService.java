package com.unimatelk.service;

import com.unimatelk.config.AppProps;
import com.unimatelk.domain.*;
import com.unimatelk.repo.*;
import com.unimatelk.security.AccountRevocation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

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
    @Autowired private ApplicationEventPublisher events;

    public SafetyService(AppUserRepository userRepo, BlockRepository blockRepo, ReportRepository reportRepo, ModerationCaseRepository caseRepo, AppProps props, UserPairLocks pairs) {
        this.userRepo = userRepo;
        this.blockRepo = blockRepo;
        this.reportRepo = reportRepo;
        this.caseRepo = caseRepo;
        this.props = props;
        this.pairs = pairs;
    }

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
        return blockRepo.save(b);
    }

    @Transactional
    public void unblock(AppUser blocker, Long blockedUserId) {
        if (blockedUserId == null) throw new IllegalArgumentException("User id is required");
        lockActors(blocker, blockedUserId);
        blockRepo.lockDirected(blocker.getId(), blockedUserId).ifPresent(blockRepo::delete);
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

    @Transactional
    public Report report(AppUser reporter, Long reportedUserId, String reason) {
        return report(reporter, reportedUserId, reason, null);
    }

    @Transactional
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

        if (count >= threshold && pair.second().active()) {
            long previous = reported.getCredentialVersion();
            reported.changeStatus("TEMP_BLOCKED");
            userRepo.save(reported);
            if (reported.getCredentialVersion() != previous) events.publishEvent(AccountRevocation.of(reported));

            boolean hasOpen = caseRepo.findFirstByReportedUserAndStatusOrderByCreatedAtDesc(reported, "OPEN").isPresent();
            if (!hasOpen) {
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

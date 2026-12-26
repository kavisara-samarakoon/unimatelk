package com.unimatelk.api;

import com.unimatelk.audit.PrivilegedAudit;
import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.ModerationCase;
import com.unimatelk.domain.Report;
import com.unimatelk.domain.ReportStatus;
import com.unimatelk.notification.InboxEvent;
import com.unimatelk.repo.ModerationCaseRepository;
import com.unimatelk.repo.ReportRepository;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.AdminService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.*;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

import static com.unimatelk.audit.AuditEvent.*;
import static org.springframework.http.HttpStatus.*;

@RestController
@RequestMapping("/api/admin")
public class AdminReportController {
    private static final int MAX_NOTE_LENGTH = 1000;
    private static final Set<String> ALLOWED_ACTIONS = Set.of("NO_ACTION", "TEMP_BLOCK", "TEMP_BLOCKED", "BAN", "UNBLOCK");

    private final AdminAuthorization authorization;
    private final ReportRepository reportRepo;
    private final AdminService adminService;
    private final ModerationCaseRepository caseRepo;
    private final PrivilegedAudit audit;
    @Autowired private ApplicationEventPublisher events;

    public AdminReportController(AdminAuthorization authorization, ReportRepository reportRepo,
                                 AdminService adminService, ModerationCaseRepository caseRepo, PrivilegedAudit audit) {
        this.authorization = authorization;
        this.reportRepo = reportRepo;
        this.adminService = adminService;
        this.caseRepo = caseRepo;
        this.audit = audit;
    }

    // ---------- DTOs ----------
    public static class ReportItem {
        public Long id;

        public Long reporterUserId;
        public String reporterEmail;

        public Long reportedUserId;
        public String reportedEmail;
        public String reportedRole;

        public String reason;
        public String details;

        public String status;

        public Instant createdAt;
        public Instant resolvedAt;
        public Long resolvedByUserId;
    }

    public static class PagedResponse<T> {
        public List<T> items;
        public int page;
        public int size;
        public long totalItems;
        public int totalPages;

        public PagedResponse(List<T> items, int page, int size, long totalItems, int totalPages) {
            this.items = items;
            this.page = page;
            this.size = size;
            this.totalItems = totalItems;
            this.totalPages = totalPages;
        }
    }

    public static class ResolveRequest {
        public String action;
        public String note;
    }

    // ---------- Endpoints ----------
    @GetMapping("/reports")
    public ResponseEntity<PagedResponse<ReportItem>> list(
            Authentication auth,
            @RequestParam(defaultValue = "OPEN") String status,
            @RequestParam(required = false) String query,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        AppUser admin = authorization.requireAdmin(auth);

        ReportStatus st;
        try {
            st = ReportStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
        } catch (Exception e) {
            throw new ResponseStatusException(BAD_REQUEST, "Unsupported report status");
        }

        int safePage = Math.max(0, page);
        int safeSize = (size <= 0 || size > 100) ? 20 : size;
        Pageable pageable = PageRequest.of(safePage, safeSize);

        Page<Report> result;
        if (query != null && !query.trim().isEmpty()) {
            String q = "%" + query.trim().toLowerCase(Locale.ROOT) + "%";
            result = reportRepo.searchByStatusFetched(st, q, pageable);
        } else {
            result = reportRepo.findByStatusFetched(st, pageable);
        }

        List<ReportItem> items = result.getContent().stream()
                .map(this::toItem)
                .collect(Collectors.toList());

        audit.disclosure(admin.getId(), Action.REPORT_LIST_READ, null);
        return ResponseEntity.ok(new PagedResponse<>(
                items,
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages()
        ));
    }

    @PostMapping("/reports/{id}/resolve")
    // Current reads remain correct under an enclosing REPEATABLE READ transaction.
    // Normal requests avoid case-index gap locks when no case has been opened.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ResponseEntity<?> resolve(Authentication auth, @PathVariable Long id,
                                     @RequestBody(required = false) ResolveRequest body) {
        AppUser admin = authorization.requireAdmin(auth);

        String action = (body == null || body.action == null || body.action.isBlank())
                ? "NO_ACTION"
                : body.action.trim().toUpperCase(Locale.ROOT);
        if (!ALLOWED_ACTIONS.contains(action)) {
            throw new ResponseStatusException(BAD_REQUEST, "Unsupported moderation action");
        }
        String canonicalAction = "TEMP_BLOCKED".equals(action) ? "TEMP_BLOCK" : action;

        String note = body == null || body.note == null || body.note.isBlank() ? null : body.note.trim();
        if (note != null && note.length() > MAX_NOTE_LENGTH) {
            throw new ResponseStatusException(BAD_REQUEST, "Resolution note must be at most " + MAX_NOTE_LENGTH + " characters");
        }

        // Lock the affected account before the report and case, even for a no-action decision.
        Long target = reportRepo.findReportedAccountId(id).orElse(null);
        if (target != null) adminService.lockResolutionAccounts(authorization, auth, target);
        Report report = reportRepo.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "Report not found"));
        if (report.getStatus() == ReportStatus.RESOLVED) {
            throw new ResponseStatusException(CONFLICT, "Report is already resolved");
        }

        AppUser reported = report.getReported();
        if (reported != null && !reported.getId().equals(target)) {
            throw new ResponseStatusException(CONFLICT, "Report has changed");
        }
        if (reported != null && admin.getId().equals(reported.getId()) && !"NO_ACTION".equals(canonicalAction)) {
            throw new ResponseStatusException(BAD_REQUEST, "Cannot restrict your own administrator account");
        }

        Instant now = Instant.now();
        State reportBefore = report.getStatus() == ReportStatus.OPEN ? State.OPEN : null;
        report.setStatus(ReportStatus.RESOLVED);
        report.setResolvedAt(now);
        report.setResolvedByUserId(admin.getId());
        reportRepo.save(report);

        Reason decision = Reason.valueOf(canonicalAction);
        audit.mutation(admin.getId(), Action.REPORT_RESOLVE, id,
                reported == null ? null : reported.getId(), reportBefore, State.RESOLVED, decision, true);
        if (events != null && report.getReporter() != null) {
            events.publishEvent(new InboxEvent(InboxEvent.Kind.REPORT_RESOLVED, report.getReporter().getId(),
                    null, null, id.toString()));
        }
        if (reported != null) {
            if (!"NO_ACTION".equals(canonicalAction)) {
                adminService.applyModerationAction(admin.getId(), reported.getId(), decision);
            }
            Long caseId = caseRepo.lockLatestOpenId(reported.getId()).orElse(null);
            State caseBefore = null;
            if (caseId != null) {
                if (caseRepo.resolveOpen(caseId, canonicalAction, note, now, admin.getId()) != 1) {
                    throw new ResponseStatusException(CONFLICT, "Moderation case has changed");
                }
                caseBefore = State.OPEN;
            } else {
                ModerationCase created = new ModerationCase();
                created.setReportedUser(reported);
                created.setCreatedAt(now);
                created.setStatus("RESOLVED");
                created.setAction(canonicalAction);
                created.setResolutionNote(note);
                created.setResolvedAt(now);
                created.setResolvedBy(admin);
                caseId = caseRepo.save(created).getId();
            }
            audit.mutation(admin.getId(), Action.MODERATION_DECISION, caseId, reported.getId(),
                    caseBefore, State.RESOLVED, decision, true);
        }

        return ResponseEntity.ok(Map.of("ok", true));
    }

    @GetMapping("/cases")
    public ResponseEntity<PagedResponse<AdminDtos.ModerationCaseCard>> cases(
            Authentication auth,
            @RequestParam(defaultValue = "OPEN") String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        AppUser admin = authorization.requireAdmin(auth);

        String st = status.trim().toUpperCase(Locale.ROOT);
        if (!"OPEN".equals(st) && !"RESOLVED".equals(st)) {
            throw new ResponseStatusException(BAD_REQUEST, "Unsupported moderation case status");
        }

        int safePage = Math.max(0, page);
        int safeSize = (size <= 0 || size > 100) ? 20 : size;
        Page<ModerationCase> result = caseRepo.findByStatusOrderByCreatedAtDesc(st, PageRequest.of(safePage, safeSize));
        List<AdminDtos.ModerationCaseCard> items = result.getContent().stream()
                .map(c -> new AdminDtos.ModerationCaseCard(
                        c.getId(),
                        c.getReportedUser().getId(),
                        c.getReportedUser().getEmail(),
                        c.getReportedUser().getName(),
                        c.getReportedUser().getStatus(),
                        c.getStatus(),
                        c.getAction(),
                        c.getResolutionNote(),
                        c.getCreatedAt(),
                        c.getResolvedAt(),
                        c.getResolvedBy() != null ? c.getResolvedBy().getEmail() : null
                ))
                .toList();

        audit.disclosure(admin.getId(), Action.CASE_LIST_READ, null);
        return ResponseEntity.ok(new PagedResponse<>(
                items,
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages()
        ));
    }

    private ReportItem toItem(Report r) {
        ReportItem it = new ReportItem();
        it.id = r.getId();

        if (r.getReporter() != null) {
            it.reporterUserId = r.getReporter().getId();
            it.reporterEmail = r.getReporter().getEmail();
        }
        if (r.getReported() != null) {
            it.reportedUserId = r.getReported().getId();
            it.reportedEmail = r.getReported().getEmail();
            it.reportedRole = AdminAuthorization.roleOf(r.getReported());
        }

        it.reason = r.getReason();
        it.details = r.getDetails();
        it.status = r.getStatus() != null ? r.getStatus().name() : null;

        it.createdAt = r.getCreatedAt();
        it.resolvedAt = r.getResolvedAt();
        it.resolvedByUserId = r.getResolvedByUserId();
        return it;
    }
}

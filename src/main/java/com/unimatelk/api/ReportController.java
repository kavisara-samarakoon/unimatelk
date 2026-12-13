package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.Report;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.SafetyService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api")
public class ReportController {

    private final CurrentUserService current;
    private final SafetyService safetyService;

    public ReportController(CurrentUserService current, SafetyService safetyService) {
        this.current = current;
        this.safetyService = safetyService;
    }

    @PostMapping("/reports/{reportedUserId}")
    public Map<String, Object> reportUser(
            Authentication auth,
            @PathVariable Long reportedUserId,
            @RequestBody(required = false) Map<String, String> body
    ) {
        AppUser me = current.requireUser(auth);

        String reason = body != null ? body.get("reason") : null;
        String details = body != null ? body.get("details") : null;
        if (reason == null || reason.isBlank()) throw new IllegalArgumentException("Reason is required");

        // SafetyService.report(reporter, reportedUserId, reason, details)
        Report r = safetyService.report(me, reportedUserId, reason, details);

        return Map.of("ok", true, "reportId", r.getId());
    }
}

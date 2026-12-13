package com.unimatelk.api;

import com.unimatelk.identity.IdentityRollout;
import com.unimatelk.identity.ReenrollmentHolds;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/cases/{caseId}/reenrollment-hold")
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class ReenrollmentHoldController {
    private final ReenrollmentHolds holds;

    ReenrollmentHoldController(ReenrollmentHolds holds) { this.holds = holds; }

    record Decision(String reason) {}

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void place(Authentication auth, @PathVariable long caseId, @RequestBody Decision decision) {
        holds.place(auth, caseId, decision.reason());
    }

    @PostMapping("/release")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void release(Authentication auth, @PathVariable long caseId, @RequestBody Decision decision) {
        holds.release(auth, caseId, decision.reason());
    }
}

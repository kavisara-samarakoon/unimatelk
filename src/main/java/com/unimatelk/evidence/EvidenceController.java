package com.unimatelk.evidence;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@ConditionalOnProperty(name = "app.moderation-evidence.enabled", havingValue = "true")
@RequestMapping("/api/moderation/evidence/cases/{caseId}/items/{ref}")
public class EvidenceController {
    private final EvidenceGovernance governance;

    EvidenceController(EvidenceGovernance governance) { this.governance = governance; }

    public record Proposal(EvidenceGovernance.HoldKind kind, String justification) {}

    @GetMapping
    public ResponseEntity<EvidenceGovernance.Original> original(Authentication auth, @PathVariable long caseId,
                                                                 @PathVariable UUID ref, HttpServletRequest request) {
        var original = governance.read(auth, caseId, ref);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body("HEAD".equals(request.getMethod()) ? null : original);
    }

    @GetMapping("/attachment")
    public ResponseEntity<byte[]> attachment(Authentication auth, @PathVariable long caseId, @PathVariable UUID ref,
                                              HttpServletRequest request) {
        var image = governance.attachment(auth, caseId, ref);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(image.contentType())
                .contentLength(image.bytes().length)
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Disposition", "attachment")
                .body("HEAD".equals(request.getMethod()) ? null : image.bytes());
    }

    @PostMapping("/holds")
    public EvidenceGovernance.HoldStatus propose(Authentication auth, @PathVariable long caseId, @PathVariable UUID ref,
                                                   @RequestBody Proposal body) {
        return governance.propose(auth, caseId, ref, body.kind(), body.justification());
    }

    @GetMapping("/holds/{holdId}")
    public ResponseEntity<EvidenceGovernance.HoldDetails> inspect(Authentication auth, @PathVariable long caseId,
                                                                  @PathVariable UUID ref, @PathVariable UUID holdId,
                                                                  HttpServletRequest request) {
        var hold = governance.inspect(auth, caseId, ref, holdId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body("HEAD".equals(request.getMethod()) ? null : hold);
    }

    @PostMapping("/holds/{holdId}/approve")
    public EvidenceGovernance.HoldStatus approve(Authentication auth, @PathVariable long caseId, @PathVariable UUID ref,
                                                   @PathVariable UUID holdId) {
        return governance.approve(auth, caseId, ref, holdId);
    }

    @PostMapping("/holds/{holdId}/review")
    public EvidenceGovernance.HoldStatus review(Authentication auth, @PathVariable long caseId, @PathVariable UUID ref,
                                                  @PathVariable UUID holdId) {
        return governance.review(auth, caseId, ref, holdId);
    }

    @PostMapping("/holds/{holdId}/release")
    public EvidenceGovernance.HoldStatus release(Authentication auth, @PathVariable long caseId, @PathVariable UUID ref,
                                                   @PathVariable UUID holdId) {
        return governance.release(auth, caseId, ref, holdId);
    }
}

package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.MatchingService;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/matches")
public class MatchingController {

    private final CurrentUserService current;
    private final MatchingService matching;
    public MatchingController(CurrentUserService current, MatchingService matching) {
        this.current = current;
        this.matching = matching;
    }

    /**
     * Day 6 + Day 7: Match feed with compatibility score, explanation, filters, pagination.
     */
    @GetMapping("/feed")
    @Transactional(readOnly = true)
    public MatchDtos.FeedResponse feed(
            Authentication auth,
            @RequestParam(required = false) String campus,
            @RequestParam(required = false) String degree,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size
    ) {
        AppUser me = current.requireUser(auth);
        return matching.getFeed(me, campus, degree, year, keyword, page, size);
    }

    /** Day 6: "Why matched" explanation for a specific user. */
    @GetMapping("/explain/{userId}")
    @Transactional(readOnly = true)
    public MatchDtos.ExplainResponse explain(
            Authentication auth,
            @PathVariable Long userId
    ) {
        AppUser me = current.requireUser(auth);
        return matching.explain(me, userId);
    }
}

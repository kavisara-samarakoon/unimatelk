package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.MatchRequest;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.MatchRequestService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/requests")
public class MatchRequestController {

    private final CurrentUserService current;
    private final MatchRequestService reqService;

    public MatchRequestController(CurrentUserService current, MatchRequestService reqService) {
        this.current = current;
        this.reqService = reqService;
    }

    @PostMapping("/{toUserId}")
    public MatchRequestDtos.RequestCard create(
            Authentication auth,
            @PathVariable Long toUserId
    ) {
        AppUser me = current.requireUser(auth);
        MatchRequest r = reqService.create(me, toUserId);
        return toCard(r);
    }

    @GetMapping("/incoming")
    public List<MatchRequestDtos.RequestCard> incoming(Authentication auth) {
        AppUser me = current.requireUser(auth);
        return reqService.incoming(me).stream().map(this::toCard).toList();
    }

    @GetMapping("/outgoing")
    public List<MatchRequestDtos.RequestCard> outgoing(Authentication auth) {
        AppUser me = current.requireUser(auth);
        return reqService.outgoing(me).stream().map(this::toCard).toList();
    }

    @PostMapping("/{requestId}/accept")
    public MatchRequestDtos.RequestCard accept(
            Authentication auth,
            @PathVariable Long requestId
    ) {
        AppUser me = current.requireUser(auth);
        return toCard(reqService.accept(me, requestId));
    }

    @PostMapping("/{requestId}/reject")
    public MatchRequestDtos.RequestCard reject(
            Authentication auth,
            @PathVariable Long requestId
    ) {
        AppUser me = current.requireUser(auth);
        return toCard(reqService.reject(me, requestId));
    }

    @DeleteMapping("/{requestId}")
    public MatchRequestDtos.RequestCard cancel(
            Authentication auth,
            @PathVariable Long requestId
    ) {
        AppUser me = current.requireUser(auth);
        return toCard(reqService.cancel(me, requestId));
    }

    private MatchRequestDtos.RequestCard toCard(MatchRequest r) {
        return new MatchRequestDtos.RequestCard(
                r.getId(),
                r.getFromUser().getId(),
                r.getFromUser().getName(),
                r.getFromUser().getPictureUrl(),
                r.getToUser().getId(),
                r.getToUser().getName(),
                r.getStatus(),
                r.getCreatedAt()
        );
    }
}

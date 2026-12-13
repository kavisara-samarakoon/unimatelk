package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.ConnectionPurpose;
import com.unimatelk.domain.MatchRequest;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.MatchRequestService;
import com.unimatelk.service.MatchRequestTransactions;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/requests")
public class MatchRequestController {

    private final CurrentUserService current;
    private final MatchRequestService reqService;
    private final MatchRequestTransactions transactions;

    public MatchRequestController(CurrentUserService current, MatchRequestService reqService,
                                  MatchRequestTransactions transactions) {
        this.current = current;
        this.reqService = reqService;
        this.transactions = transactions;
    }

    @PostMapping("/{toUserId}")
    public MatchRequestDtos.RequestCard create(
            Authentication auth,
            @PathVariable Long toUserId,
            @RequestBody(required = false) MatchRequestDtos.CreateRequest request
    ) {
        return toCard(transactions.run(() -> {
            AppUser me = current.requireUser(auth);
            if (request == null) throw new IllegalArgumentException("Request purpose must be ROOMMATE or SOCIAL");
            return reqService.create(me, toUserId, request.requiredPurpose());
        }));
    }

    @GetMapping("/incoming")
    @Transactional(readOnly = true)
    public List<MatchRequestDtos.RequestCard> incoming(Authentication auth) {
        AppUser me = current.requireUser(auth);
        return reqService.incoming(me).stream().map(request -> toCard(request,
                request.getPurpose() == ConnectionPurpose.ROOMMATE
                        && (!me.isRoommateSeeking() || !request.getFromUser().isRoommateSeeking()))).toList();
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
        return toCard(transactions.run(() -> reqService.accept(current.requireUser(auth), requestId)));
    }

    @PostMapping("/{requestId}/reject")
    public MatchRequestDtos.RequestCard reject(
            Authentication auth,
            @PathVariable Long requestId
    ) {
        return toCard(transactions.run(() -> reqService.reject(current.requireUser(auth), requestId)));
    }

    @DeleteMapping("/{requestId}")
    public MatchRequestDtos.RequestCard cancel(
            Authentication auth,
            @PathVariable Long requestId
    ) {
        return toCard(transactions.run(() -> reqService.cancel(current.requireUser(auth), requestId)));
    }

    @ExceptionHandler(MatchRequestTransactions.Unavailable.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public Map<String, String> temporarilyUnavailable() {
        return Map.of("message", "The connection request is temporarily busy. Please try again.");
    }

    private MatchRequestDtos.RequestCard toCard(MatchRequest r) {
        return toCard(r, false);
    }

    private MatchRequestDtos.RequestCard toCard(MatchRequest r, boolean roommateAcceptancePaused) {
        return new MatchRequestDtos.RequestCard(
                r.getId(),
                r.getFromUser().getId(),
                r.getFromUser().getName(),
                r.getFromUser().getPictureUrl(),
                r.getToUser().getId(),
                r.getToUser().getName(),
                r.getPurpose(),
                r.getStatus(),
                r.getCreatedAt(),
                roommateAcceptancePaused
        );
    }
}

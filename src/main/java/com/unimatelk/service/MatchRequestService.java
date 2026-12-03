package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.ConnectionPurpose;
import com.unimatelk.domain.MatchRequest;
import com.unimatelk.repo.BlockRepository;
import com.unimatelk.repo.MatchRequestRepository;
import com.unimatelk.repo.ProfileRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
public class MatchRequestService {
    private final MatchRequestRepository requests;
    private final BlockRepository blocks;
    private final ChatService chat;
    private final UserPairLocks pairs;
    private final ProfileRepository profiles;

    public MatchRequestService(MatchRequestRepository requests, BlockRepository blocks, ChatService chat,
                               UserPairLocks pairs, ProfileRepository profiles) {
        this.requests = requests;
        this.blocks = blocks;
        this.chat = chat;
        this.pairs = pairs;
        this.profiles = profiles;
    }

    @Transactional
    public MatchRequest create(AppUser from, Long toUserId, ConnectionPurpose purpose) {
        if (purpose == null) throw new IllegalArgumentException("Request purpose must be ROOMMATE or SOCIAL");
        if (toUserId == null || toUserId <= 0) throw new IllegalArgumentException("User id is required");
        if (from.getId().equals(toUserId)) throw new IllegalArgumentException("You cannot match with yourself");

        long version = from.getCredentialVersion();
        var pair = pairs.lock(from.getId(), toUserId);
        requireActiveActor(pair.first(), version);
        requireAvailable(pair);
        var rows = requests.lockBetween(from.getId(), toUserId);
        if (purpose == ConnectionPurpose.ROOMMATE) requireRoommateEligibility(from.getId(), toUserId);
        for (String status : List.of("ACCEPTED", "PENDING")) {
            for (MatchRequest row : rows) {
                if (!status.equals(row.getStatus())) continue;
                if (row.getPurpose() == purpose) return row;
                if ("ACCEPTED".equals(status)) throw new IllegalArgumentException("You are already connected");
                throw new IllegalArgumentException("A different request is already pending for this connection");
            }
        }
        var existing = rows.stream().filter(row -> row.getPurpose() == purpose
                && row.getFromUser().getId().equals(from.getId())).findFirst();
        if (existing.isPresent()) {
            var row = existing.get();
            if (!List.of("CANCELLED", "REJECTED").contains(row.getStatus())) {
                throw new IllegalArgumentException("Request cannot be reopened");
            }
            return update(row, "PENDING");
        }

        return requests.save(new MatchRequest(pair.first().user(), pair.second().user(), purpose));
    }

    public List<MatchRequest> incoming(AppUser me) {
        return requests.findByToUserAndStatusOrderByCreatedAtDesc(me, "PENDING").stream()
                .filter(row -> available(me, row.getFromUser())).toList();
    }

    public List<MatchRequest> outgoing(AppUser me) {
        return requests.findByFromUserAndStatusOrderByCreatedAtDesc(me, "PENDING").stream()
                .filter(row -> available(me, row.getToUser())).toList();
    }

    @Transactional
    public MatchRequest accept(AppUser me, Long requestId) {
        return change(me, requestId, "ACCEPTED");
    }

    @Transactional
    public MatchRequest reject(AppUser me, Long requestId) {
        return change(me, requestId, "REJECTED");
    }

    @Transactional
    public MatchRequest cancel(AppUser me, Long requestId) {
        return change(me, requestId, "CANCELLED");
    }

    private MatchRequest change(AppUser me, Long id, String status) {
        var owners = requests.findParticipants(id)
                .orElseThrow(() -> new IllegalArgumentException("Request not found"));
        Long owner = "CANCELLED".equals(status) ? owners.getFromId() : owners.getToId();
        if (!owner.equals(me.getId())) throw new AccessDeniedException("Not your request");

        long version = me.getCredentialVersion();
        var pair = pairs.lock(owners.getFromId(), owners.getToId());
        requireActiveActor("CANCELLED".equals(status) ? pair.first() : pair.second(), version);
        if ("ACCEPTED".equals(status)) requireAvailable(pair);
        var rows = requests.lockBetween(owners.getFromId(), owners.getToId());
        var row = rows.stream().filter(candidate -> candidate.getId().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Request not found"));
        if (!"PENDING".equals(row.getStatus())) throw new IllegalArgumentException("Request is not pending");

        if ("ACCEPTED".equals(status)) {
            if (row.getPurpose() == null) {
                throw new IllegalArgumentException("This older request has no purpose. Decline it or ask the sender to cancel and send a new request.");
            }
            if (row.getPurpose() == ConnectionPurpose.ROOMMATE) {
                requireRoommateEligibility(owners.getFromId(), owners.getToId());
            }
            var prior = rows.stream().filter(candidate -> "ACCEPTED".equals(candidate.getStatus())).findFirst();
            // Normalize reciprocal pending rows left by the old flow without removing historical data.
            rows.stream().filter(candidate -> candidate != row && "PENDING".equals(candidate.getStatus()))
                    .forEach(candidate -> update(candidate, "CANCELLED"));
            chat.createRoomIfAbsent(pair.first().user(), pair.second().user());
            if (prior.isPresent()) {
                update(row, "CANCELLED");
                return prior.get();
            }
        }
        return update(row, status);
    }

    private MatchRequest update(MatchRequest row, String status) {
        row.setStatus(status);
        row.setUpdatedAt(Instant.now());
        return requests.save(row);
    }

    private void requireRoommateEligibility(long first, long second) {
        // Keep the locking order consistent with the user pair and hold both profile locks through commit.
        String low = RoommateEligibility.declaredGender(profiles.lockDeclaredGender(Math.min(first, second)).orElse(null));
        String high = RoommateEligibility.declaredGender(profiles.lockDeclaredGender(Math.max(first, second)).orElse(null));
        if (!RoommateEligibility.allows(low, high)) {
            throw new IllegalArgumentException("Roommate requests require both students to declare the same eligible gender");
        }
    }

    private boolean available(AppUser me, AppUser other) {
        return "ACTIVE".equals(other.getStatus()) && !isBlocked(me, other);
    }

    private void requireActiveActor(UserPairLocks.Account actor, long version) {
        if (!actor.authorized(version)) {
            throw new AccessDeniedException("Account is not available");
        }
    }

    private void requireAvailable(UserPairLocks.Pair pair) {
        if (!pair.active() || !blocks.lockBetween(pair.first().user().getId(), pair.second().user().getId()).isEmpty()) {
            throw new IllegalArgumentException("That user or request is not available");
        }
    }

    public boolean isMatched(AppUser a, AppUser b) {
        return requests.existsByFromUserAndToUserAndStatus(a, b, "ACCEPTED")
                || requests.existsByFromUserAndToUserAndStatus(b, a, "ACCEPTED");
    }

    public boolean isBlocked(AppUser a, AppUser b) {
        return blocks.existsEitherDirection(a, b);
    }
}

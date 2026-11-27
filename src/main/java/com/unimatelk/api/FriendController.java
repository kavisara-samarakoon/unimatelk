package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.domain.MatchRequest;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.repo.MatchRequestRepository;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
public class FriendController {

    private final CurrentUserService current;
    private final MatchRequestRepository requestRepo;

    public FriendController(CurrentUserService current, MatchRequestRepository requestRepo) {
        this.current = current;
        this.requestRepo = requestRepo;
    }

    @GetMapping("/friends")
    public List<FriendCard> friends(Authentication auth) {
        AppUser me = current.requireUser(auth);

        Map<Long, FriendCard> friends = new LinkedHashMap<>();
        for (MatchRequest request : requestRepo.findAcceptedForUser(me.getId())) {
            AppUser other = request.getFromUser().getId().equals(me.getId())
                    ? request.getToUser() : request.getFromUser();
            if (!other.getId().equals(me.getId()) && "ACTIVE".equals(other.getStatus())) {
                friends.putIfAbsent(other.getId(), new FriendCard(other.getId(), other.getName(), other.getEmail(),
                        other.getPictureUrl(), other.getRole(), other.getStatus()));
            }
        }
        return List.copyOf(friends.values());
    }

    public record FriendCard(Long id, String name, String email, String picture, String role, String status) {}
}

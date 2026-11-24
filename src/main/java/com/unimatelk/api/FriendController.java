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
    public List<Map<String, Object>> friends(Authentication auth) {
        AppUser me = current.requireUser(auth);

        List<MatchRequest> accepted = requestRepo.findAcceptedForUser(me.getId());

        List<Map<String, Object>> out = new ArrayList<>();
        for (MatchRequest r : accepted) {

            // ✅ These fields must match your MatchRequest entity.
            // If you used Version B in repository, replace getFromUser/getToUser accordingly.
            AppUser other = r.getFromUser().getId().equals(me.getId()) ? r.getToUser() : r.getFromUser();

            out.add(Map.of(
                    "id", other.getId(),
                    "name", other.getName(),
                    "email", other.getEmail(),
                    "picture", other.getPictureUrl(),
                    "role", other.getRole(),
                    "status", other.getStatus()
            ));
        }

        return out;
    }
}

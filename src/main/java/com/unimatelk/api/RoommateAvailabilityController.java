package com.unimatelk.api;

import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.AccountEvidence;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.FORBIDDEN;

@RestController
@RequestMapping("/api/my/roommate-availability")
public class RoommateAvailabilityController {
    private final CurrentUserService current;
    private final AppUserRepository users;
    private final AdminAuthorization admins;

    RoommateAvailabilityController(CurrentUserService current, AppUserRepository users, AdminAuthorization admins) {
        this.current = current;
        this.users = users;
        this.admins = admins;
    }

    @GetMapping
    Availability get(Authentication auth) {
        var account = current.requireUser(auth);
        requireStudent(account.getId(), account.getRole());
        return Availability.from(account.isRoommateSeeking());
    }

    @PutMapping
    @Transactional(timeout = 5)
    Availability update(Authentication auth, @RequestBody Map<String, Object> body) {
        Object state = body.get("state");
        if (body.size() != 1 || !("SEEKING".equals(state) || "PAUSED".equals(state))) {
            throw new ResponseStatusException(BAD_REQUEST, "Roommate availability must be SEEKING or PAUSED.");
        }
        var evidence = current.evidence(auth);
        long accountId = evidence.accountId();
        var account = users.lockAccountState(accountId).orElseThrow(AccountEvidence::unauthorized);
        evidence.checkLocked(account);
        requireStudent(accountId, account.getRole());
        boolean seeking = "SEEKING".equals(state);
        if (seeking != (account.getRoommateSeeking().intValue() == 1)) {
            users.updateRoommateSeeking(accountId, seeking);
        }
        return Availability.from(seeking);
    }

    private void requireStudent(long id, String role) {
        if (!"STUDENT".equals(role) || admins.isApprovedAccountId(id)) {
            throw new ResponseStatusException(FORBIDDEN, "Student account required.");
        }
    }

    record Availability(String state) {
        static Availability from(boolean seeking) {
            return new Availability(seeking ? "SEEKING" : "PAUSED");
        }
    }
}

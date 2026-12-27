package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.AccountEvidence;
import org.springframework.stereotype.Component;

@Component
public class UserPairLocks {
    private final AppUserRepository users;

    public UserPairLocks(AppUserRepository users) {
        this.users = users;
    }

    public record Account(AppUser user, String status, long credentialVersion, AppUserRepository.AccountState state) {
        public Account(AppUser user, String status, long credentialVersion) {
            this(user, status, credentialVersion, null);
        }
        boolean active() {
            return "ACTIVE".equals(status);
        }

        boolean availableTo(AppUser viewer) {
            return active() && (!ProfileVisibility.enforcing(viewer)
                    || (state != null && state.getIdentityHold().intValue() == 0 && state.getEmailVerified().intValue() != 0));
        }

        String role() {
            return state == null ? user.getRole() : state.getRole();
        }

        boolean roommateSeeking() {
            return state == null ? user.isRoommateSeeking() : state.getRoommateSeeking().intValue() == 1;
        }

        boolean authorized(AppUser actor) {
            var evidence = actor.authenticationEvidence();
            if (evidence == null) return active() && actor.getCredentialVersion() == credentialVersion;
            if (!evidence.enforcing()) return active() && evidence.version() == credentialVersion;
            if (!Long.valueOf(evidence.accountId()).equals(user.getId()) || state == null) throw AccountEvidence.unauthorized();
            evidence.checkLocked(state);
            return true;
        }
    }

    public record Pair(Account first, Account second) {
        boolean availableTo(AppUser viewer) {
            return first.availableTo(viewer) && second.availableTo(viewer);
        }
    }

    /** Writers acquire both user rows in ascending order before touching relationships or chat. */
    public Pair lock(long first, long second) {
        if (first == second) throw new IllegalArgumentException("Two different users are required");
        Account low = lockUser(Math.min(first, second));
        Account high = lockUser(Math.max(first, second));
        return first < second ? new Pair(low, high) : new Pair(high, low);
    }

    private Account lockUser(long id) {
        // A managed entity can still contain an earlier REPEATABLE READ snapshot when the lock is acquired.
        var state = users.lockAccountState(id).orElseThrow(() -> new IllegalArgumentException("User not found"));
        AppUser user = users.findById(id).orElseThrow(() -> new IllegalArgumentException("User not found"));
        return new Account(user, state.getStatus(), state.getCredentialVersion(), state);
    }
}

package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import org.springframework.stereotype.Component;

@Component
public class UserPairLocks {
    private final AppUserRepository users;

    public UserPairLocks(AppUserRepository users) {
        this.users = users;
    }

    public record Account(AppUser user, String status, long credentialVersion) {
        boolean active() {
            return "ACTIVE".equals(status);
        }

        boolean authorized(long version) {
            return active() && version == credentialVersion;
        }
    }

    public record Pair(Account first, Account second) {
        boolean active() {
            return first.active() && second.active();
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
        return new Account(user, state.getStatus(), state.getCredentialVersion());
    }
}

package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.AccountEvidence;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.security.Principal;

@Service
public class CurrentUserService {
    private final AppUserRepository users;
    private boolean enforcing;

    public CurrentUserService(AppUserRepository users) {
        this.users = users;
    }

    @Value("${app.identity.mode:compatibility}")
    void identityMode(String mode) { enforcing = "enforcing".equals(mode); }

    public AccountEvidence evidence(Authentication authentication) {
        return AccountEvidence.from(authentication, enforcing);
    }

    /** Resolve an existing account without touching its profile, status or activity. */
    public AppUser requireUser(Authentication authentication) {
        var evidence = evidence(authentication);
        var user = users.findById(evidence.accountId()).orElseThrow(AccountEvidence::unauthorized);
        evidence.check(user);
        user.attachAuthenticationEvidence(evidence);
        return user;
    }

    /** Use inside the same transaction as a protected single-account mutation. */
    public AppUser requireWriter(Authentication authentication) {
        if (!enforcing) return requireUser(authentication);
        var evidence = evidence(authentication);
        evidence.checkLocked(users.lockAccountState(evidence.accountId()).orElseThrow(AccountEvidence::unauthorized));
        return requireUser(authentication);
    }

    public AppUser requireExistingActiveSessionUser(Principal principal) {
        try {
            if (principal instanceof Authentication auth) return requireUser(auth);
        } catch (RuntimeException denied) {
            // Keep account and repository details out of STOMP errors.
        }
        throw new AccessDeniedException("Chat operation denied");
    }
}

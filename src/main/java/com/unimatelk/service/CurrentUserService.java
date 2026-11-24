package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.GoogleAccountPrincipal;
import com.unimatelk.security.LocalAccountPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;

@Service
public class CurrentUserService {
    private final AppUserRepository users;

    public CurrentUserService(AppUserRepository users) {
        this.users = users;
    }

    /** Resolve an existing account without touching its profile, status or activity. */
    public AppUser requireUser(Authentication authentication) {
        if (!(authentication instanceof OAuth2AuthenticationToken token) || !token.isAuthenticated()) {
            throw unauthorized();
        }

        AppUser user;
        if ("local".equals(token.getAuthorizedClientRegistrationId())
                && token.getPrincipal() instanceof LocalAccountPrincipal local
                && local.accountId() != null && local.accountId() > 0
                && local.getAttributes().get("email") instanceof String email && !email.isBlank()) {
            user = users.findById(local.accountId())
                    .filter(account -> local.accountId().equals(account.getId())
                            && email.equals(account.getEmail()) && "LOCAL".equals(account.getAuthProvider())
                            && local.matchesCredentialVersion(account.getCredentialVersion()))
                    .orElseThrow(CurrentUserService::unauthorized);
        } else if (GoogleAccountPrincipal.REGISTRATION_ID.equals(token.getAuthorizedClientRegistrationId())
                && token.getPrincipal() instanceof GoogleAccountPrincipal google && google.accountId() > 0) {
            user = users.findById(google.accountId())
                    .filter(account -> Long.valueOf(google.accountId()).equals(account.getId())
                            && "GOOGLE".equals(account.getAuthProvider())
                            && GoogleAccountPrincipal.ISSUER.equals(account.getGoogleIssuer())
                            && account.getGoogleSubject() != null
                            && account.getGoogleSubject().equals(google.getSubject()))
                    .orElseThrow(CurrentUserService::unauthorized);
        } else {
            throw unauthorized();
        }

        if (!"ACTIVE".equals(user.getStatus())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Account is not active");
        }
        return user;
    }

    public AppUser requireExistingActiveSessionUser(Principal principal) {
        try {
            if (principal instanceof Authentication auth) return requireUser(auth);
        } catch (RuntimeException denied) {
            // Keep account and repository details out of STOMP errors.
        }
        throw new AccessDeniedException("Chat operation denied");
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid account identity");
    }
}

package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.LocalAccountPrincipal;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.net.URL;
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
                            && email.equals(account.getEmail()) && "LOCAL".equals(account.getAuthProvider()))
                    .orElseThrow(CurrentUserService::unauthorized);
        } else if ("google".equals(token.getAuthorizedClientRegistrationId())
                && token.getPrincipal() instanceof OidcUser oidc
                && oidc.getIdToken() != null && isGoogleIssuer(oidc.getIdToken().getClaims().get("iss"))
                && oidc.getIdToken().getClaims().get("sub") instanceof String subject && !subject.isBlank()
                && Boolean.TRUE.equals(oidc.getIdToken().getClaims().get("email_verified"))
                && oidc.getIdToken().getClaims().get("email") instanceof String email && !email.isBlank()) {
            // Compatibility for existing Google accounts until provider identity is bound in the database.
            user = users.findByEmail(email)
                    .filter(account -> account.getId() != null && account.getId() > 0
                            && email.equals(account.getEmail()) && "GOOGLE".equals(account.getAuthProvider()))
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

    private static boolean isGoogleIssuer(Object issuer) {
        return "https://accounts.google.com".equals(issuer instanceof URL url ? url.toExternalForm() : issuer);
    }

    private static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid account identity");
    }
}

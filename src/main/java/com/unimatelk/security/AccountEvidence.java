package com.unimatelk.security;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository.AccountState;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;

/** Immutable identity and version read exclusively from the server-issued principal. */
public record AccountEvidence(long accountId, long version, String provider, String email, String subject,
                              boolean enforcing) {
    public static AccountEvidence from(Authentication authentication, boolean enforcing) {
        if (!(authentication instanceof OAuth2AuthenticationToken token) || !token.isAuthenticated()) throw unauthorized();
        if ("local".equals(token.getAuthorizedClientRegistrationId())
                && token.getPrincipal() instanceof LocalAccountPrincipal local
                && local.accountId() != null && local.accountId() > 0
                && (!enforcing || local.hasCurrentFormat())
                && local.getAttributes().get("email") instanceof String email && !email.isBlank()) {
            return new AccountEvidence(local.accountId(), local.credentialVersion(), "LOCAL", email, null, enforcing);
        }
        if (GoogleAccountPrincipal.REGISTRATION_ID.equals(token.getAuthorizedClientRegistrationId())
                && token.getPrincipal() instanceof GoogleAccountPrincipal google && google.accountId() > 0
                && (!enforcing || google.hasCurrentFormat())) {
            return new AccountEvidence(google.accountId(), google.credentialVersion(), "GOOGLE", null, google.getSubject(), enforcing);
        }
        throw unauthorized();
    }

    public void check(AppUser account) {
        if (!Long.valueOf(accountId).equals(account.getId()) || !matches(account.getCredentialVersion(),
                account.getAuthProvider(), account.getEmail(), account.getGoogleIssuer(), account.getGoogleSubject())) {
            throw unauthorized();
        }
        checkPolicy(account.getStatus(), account.isIdentityHeld(), account.isEmailVerified());
    }

    public void checkLocked(AccountState state) {
        if (version != state.getCredentialVersion()) throw unauthorized();
        if (enforcing && !matches(state.getCredentialVersion(), state.getAuthProvider(), state.getEmail(),
                state.getGoogleIssuer(), state.getGoogleSubject())) throw unauthorized();
        checkPolicy(state.getStatus(), enforcing && state.getIdentityHold().intValue() != 0,
                enforcing && state.getEmailVerified().intValue() != 0);
    }

    private boolean matches(long liveVersion, String liveProvider, String liveEmail, String issuer, String liveSubject) {
        return version == liveVersion && provider.equals(liveProvider)
                && ("LOCAL".equals(provider) ? email.equals(liveEmail)
                        : GoogleAccountPrincipal.ISSUER.equals(issuer) && subject != null && Objects.equals(subject, liveSubject));
    }

    private void checkPolicy(String status, boolean held, boolean verified) {
        if (!"ACTIVE".equals(status)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Account is not active");
        if (enforcing && (held || !verified)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Email verification required");
        }
    }

    public static ResponseStatusException unauthorized() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid account identity");
    }
}

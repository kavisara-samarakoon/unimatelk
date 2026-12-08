package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.security.LocalAccountPrincipal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Set;

@Service
public class AdminAuthorization {
    private final CurrentUserService current;
    private final Set<Long> approvedAccountIds;

    public AdminAuthorization(CurrentUserService current, @Value("${app.approved-admin-account-ids:}") String accountIds) {
        this.current = current;
        this.approvedAccountIds = parseApprovedIds(accountIds);
    }

    public AppUser requireAdmin(Authentication authentication) {
        AppUser user = current.requireUser(authentication);
        if (!isApprovedAdmin(authentication, user)) throw new AccessDeniedException("Admin only");
        return user;
    }

    /** The account must come from the current-user resolver for this authentication. */
    public boolean isApprovedAdmin(Authentication authentication, AppUser user) {
        return authentication instanceof OAuth2AuthenticationToken token && token.isAuthenticated()
                && "local".equals(token.getAuthorizedClientRegistrationId())
                && token.getPrincipal() instanceof LocalAccountPrincipal principal
                && principal.accountId() != null && principal.accountId().equals(user.getId())
                && principal.getAttributes().get("email") instanceof String email && !email.isBlank()
                && principal.matchesCredentialVersion(user.getCredentialVersion())
                && email.equals(user.getEmail()) && eligibleForAdminAccess(user);
    }

    /** Account-level requirements only. Each administrative request still requires a valid local principal. */
    public boolean eligibleForAdminAccess(AppUser user) {
        return isApprovedAccountId(user.getId())
                && "LOCAL".equals(user.getAuthProvider()) && "ACTIVE".equals(user.getStatus())
                && "ADMIN".equals(user.getRole());
    }

    public boolean isApprovedAccountId(Long id) {
        return id != null && approvedAccountIds.contains(id);
    }

    private static Set<Long> parseApprovedIds(String accountIds) {
        if (accountIds == null || accountIds.isBlank()) return Set.of();
        Set<Long> ids = new HashSet<>();
        for (String entry : accountIds.split(",", -1)) {
            try {
                long id = Long.parseLong(entry.trim());
                if (id <= 0) throw new NumberFormatException();
                ids.add(id);
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException("app.approved-admin-account-ids must contain positive account IDs");
            }
        }
        return Set.copyOf(ids);
    }
}

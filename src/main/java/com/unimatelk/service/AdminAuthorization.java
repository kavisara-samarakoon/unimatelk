package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.LocalAccountPrincipal;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

@Service
public class AdminAuthorization {
    private final AppUserRepository users;
    private final Set<Long> approvedAccountIds;

    public AdminAuthorization(AppUserRepository users, @Value("${app.approved-admin-account-ids:}") String accountIds) {
        this.users = users;
        this.approvedAccountIds = parseApprovedIds(accountIds);
    }

    public AppUser requireAdmin(Authentication authentication) {
        return findApprovedAdmin(authentication).orElseThrow(() -> new AccessDeniedException("Admin only"));
    }

    public Optional<AppUser> findApprovedAdmin(Authentication authentication) {
        if (!(authentication instanceof OAuth2AuthenticationToken token) || !token.isAuthenticated()
                || !"local".equals(token.getAuthorizedClientRegistrationId())
                || !(token.getPrincipal() instanceof LocalAccountPrincipal principal)
                || !(principal.getAttributes().get("email") instanceof String email) || email.isBlank()) {
            return Optional.empty();
        }

        Long id = principal.accountId();
        if (id == null || !approvedAccountIds.contains(id)) {
            return Optional.empty();
        }

        return users.findById(id).filter(user -> id.equals(user.getId()) && email.equals(user.getEmail())
                && "LOCAL".equals(user.getAuthProvider()) && "ACTIVE".equals(user.getStatus())
                && "ADMIN".equals(user.getRole()));
    }

    private static Set<Long> parseApprovedIds(String accountIds) {
        if (accountIds.isBlank()) return Set.of();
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

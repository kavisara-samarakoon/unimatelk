package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.identity.StaffApprovals;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.AccountEvidence;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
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
    private StaffApprovals approvals;

    public AdminAuthorization(CurrentUserService current, @Value("${app.approved-admin-account-ids:}") String accountIds) {
        this.current = current;
        this.approvedAccountIds = parseApprovedIds(accountIds);
    }

    public AppUser requireAdmin(Authentication authentication) {
        AppUser user = current.requireUser(authentication);
        if (!isApprovedAdmin(authentication, user)) throw new AccessDeniedException("Admin only");
        return user;
    }

    @Autowired(required = false)
    void useDurableApprovals(StaffApprovals approvals) { this.approvals = approvals; }

    public void verifyStaffConfiguration() { approvals.verifyConfiguration(approvedAccountIds); }

    /** Lock actor and target by ID before dependent writes, then resolve staff authority again. */
    public AppUser requireWriteTarget(Authentication authentication, long targetId, AppUserRepository users) {
        var actor = requireAdmin(authentication);
        if (approvals == null) return users.lockById(targetId).or(() -> users.findById(targetId))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        var evidence = current.evidence(authentication);
        var target = targetId < evidence.accountId() ? lockTarget(users, targetId) : null;
        var state = users.lockAccountState(evidence.accountId()).orElseThrow(AccountEvidence::unauthorized);
        evidence.checkLocked(state);
        if (!"ADMIN".equals(state.getRole()) || !isApprovedAdmin(authentication, actor)) {
            throw new AccessDeniedException("Admin only");
        }
        return target == null ? lockTarget(users, targetId) : target;
    }

    private static AppUser lockTarget(AppUserRepository users, long id) {
        return users.lockById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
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
        return user.getId() != null && approvedAccountIds.contains(user.getId())
                && (approvals == null || approvals.contains(user.getId()))
                && "LOCAL".equals(user.getAuthProvider()) && "ACTIVE".equals(user.getStatus())
                && "ADMIN".equals(user.getRole());
    }

    /** Identifies a server-issued local principal for an attempted action, even after revocation. */
    public boolean isConfiguredStaff(Long id) {
        return id != null && approvedAccountIds.contains(id);
    }

    public boolean isApprovedAccountId(Long id) {
        return id != null && (approvedAccountIds.contains(id) || approvals != null && approvals.contains(id));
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

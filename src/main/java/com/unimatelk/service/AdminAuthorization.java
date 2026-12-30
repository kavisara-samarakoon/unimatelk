package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.identity.StaffApprovals;
import com.unimatelk.staff.StaffCredentialStore;
import com.unimatelk.staff.StaffSession;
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
    public static final long MAIN_ADMIN_ID = 5L;
    private final CurrentUserService current;
    private final Set<Long> approvedAccountIds;
    private StaffApprovals approvals;
    private StaffSession staffSession;
    private StaffCredentialStore staffCredentials;

    public AdminAuthorization(CurrentUserService current, @Value("${app.approved-admin-account-ids:}") String accountIds) {
        this.current = current;
        this.approvedAccountIds = parseApprovedIds(accountIds);
    }

    public AppUser requireAdmin(Authentication authentication) {
        AppUser user = current.requireUser(authentication);
        if (!isApprovedAdmin(authentication, user)) throw new AccessDeniedException("Admin only");
        return user;
    }

    public AppUser requireMainAdmin(Authentication authentication) {
        var actor = requireAdmin(authentication);
        if (actor.getId() != MAIN_ADMIN_ID) throw new AccessDeniedException("Main administrator only");
        return actor;
    }

    public static String roleOf(AppUser user) {
        if (!"ADMIN".equals(user.getRole())) return "STUDENT";
        return user.getId() != null && user.getId() == MAIN_ADMIN_ID ? "MAIN_ADMIN" : "ADMIN";
    }

    public static void requireStatusAuthority(long actorId, long targetId, String storedRole) {
        if ("ADMIN".equals(storedRole) && (targetId == MAIN_ADMIN_ID || actorId != MAIN_ADMIN_ID)) {
            throw new AccessDeniedException("Staff status is protected");
        }
    }

    @Autowired(required = false)
    void useDurableApprovals(StaffApprovals approvals) { this.approvals = approvals; }

    @Autowired(required = false)
    void useStaffMfa(StaffSession sessions, StaffCredentialStore credentials) {
        staffSession = sessions;
        staffCredentials = credentials;
    }

    public void verifyStaffConfiguration() {
        boolean configured = approvedAccountIds.contains(MAIN_ADMIN_ID);
        approvals.verifyMainAdminConfiguration(configured, MAIN_ADMIN_ID);
        if (configured) staffSession.requireMainAdminPin();
    }

    public boolean changeMembership(Authentication authentication, long targetId, boolean grant) {
        requireMainAdmin(authentication);
        if (targetId == MAIN_ADMIN_ID) throw new AccessDeniedException("Main administrator membership is protected");
        if (grant) return approvals.grant(targetId);
        if (!approvals.revoke(targetId)) return false;
        staffCredentials.revokeAll(targetId);
        return true;
    }

    /** Lock actor and target by ID before dependent writes, then resolve staff authority again. */
    public AppUser requireWriteTarget(Authentication authentication, long targetId, AppUserRepository users) {
        return requireWriteTarget(authentication, targetId, users, false);
    }

    public AppUser requireSensitiveWriteTarget(Authentication authentication, long targetId, AppUserRepository users) {
        return requireWriteTarget(authentication, targetId, users, true);
    }

    private AppUser requireWriteTarget(Authentication authentication, long targetId, AppUserRepository users,
                                       boolean highlySensitive) {
        var actor = requireAdmin(authentication);

        var evidence = current.evidence(authentication);
        var target = targetId < evidence.accountId() ? lockTarget(users, targetId) : null;
        var state = users.lockAccountState(evidence.accountId()).orElseThrow(AccountEvidence::unauthorized);
        evidence.checkLocked(state);
        if (target == null) target = lockTarget(users, targetId);
        if (!"ADMIN".equals(state.getRole()) || !isStaffIdentity(authentication, actor)) {
            throw new AccessDeniedException("Admin only");
        }
        var verifiedCredentials = staffCredentials.verifiedCredentialIds(actor.getId());
        if (!staffSession.authorized(actor.getId(), state.getCredentialVersion(), false, verifiedCredentials)) {
            throw new AccessDeniedException("Admin only");
        }
        boolean fresh = highlySensitive || "ADMIN".equals(target.getRole())
                ? staffSession.authorizedSensitive(actor.getId(), state.getCredentialVersion(), verifiedCredentials)
                : staffSession.authorized(actor.getId(), state.getCredentialVersion(), true, verifiedCredentials);
        if (!fresh) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "Fresh staff verification required");
        }
        return target;
    }

    private static AppUser lockTarget(AppUserRepository users, long id) {
        return users.lockById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
    }

    /** The account must come from the current-user resolver for this authentication. */
    public boolean isApprovedAdmin(Authentication authentication, AppUser user) {
        return isStaffIdentity(authentication, user) && staffSession != null
                && staffSession.authorized(user.getId(), user.getCredentialVersion(), false,
                        staffCredentials.verifiedCredentialIds(user.getId()));
    }

    /** Separate case authorities still require the existing sensitive staff assertion. */
    public boolean hasFreshSensitiveAuthority(Authentication authentication, AppUser user) {
        return isStaffIdentity(authentication, user) && staffSession != null
                && staffSession.authorizedSensitive(user.getId(), user.getCredentialVersion(),
                        staffCredentials.verifiedCredentialIds(user.getId()));
    }

    public boolean inspectApprovedAdmin(Authentication authentication, AppUser user) {
        return isStaffIdentity(authentication, user) && staffSession != null
                && staffSession.inspectAuthority(user.getId(), user.getCredentialVersion(),
                        staffCredentials.verifiedCredentialIds(user.getId()));
    }

    public boolean isStaffIdentity(Authentication authentication, AppUser user) {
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
        return user.getId() != null && (user.getId() != MAIN_ADMIN_ID || approvedAccountIds.contains(MAIN_ADMIN_ID))
                && approvals != null && approvals.contains(user.getId()) && user.isEmailVerified()
                && "LOCAL".equals(user.getAuthProvider()) && "ACTIVE".equals(user.getStatus())
                && "ADMIN".equals(user.getRole());
    }

    /** Identifies a server-issued local principal for an attempted action, even after revocation. */
    public boolean isConfiguredStaff(Long id) {
        return id != null && (approvedAccountIds.contains(id) || isApprovedAccountId(id));
    }

    public boolean isApprovedAccountId(Long id) {
        return id != null && (id == MAIN_ADMIN_ID && approvedAccountIds.contains(MAIN_ADMIN_ID)
                || approvals != null && approvals.contains(id));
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

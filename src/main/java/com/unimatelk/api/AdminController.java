package com.unimatelk.api;

import com.unimatelk.notice.SecurityNotice;
import com.unimatelk.notification.InboxEvent;
import com.unimatelk.audit.PrivilegedAudit;
import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.security.AccountRevocation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

import static com.unimatelk.audit.AuditEvent.*;

@RestController
@RequestMapping("/api/admin")
public class AdminController {
    private static final long DIRECTORY_WINDOW_OFFSET = 1_000;
    private static final Set<String> ALLOWED_STATUSES = Set.of("ACTIVE", "TEMP_BLOCKED", "BANNED");

    private final AppUserRepository userRepo;
    private final AdminAuthorization authorization;
    private final PrivilegedAudit audit;
    @Autowired private ApplicationEventPublisher events;

    public AdminController(AppUserRepository userRepo, AdminAuthorization authorization, PrivilegedAudit audit) {
        this.userRepo = userRepo;
        this.authorization = authorization;
        this.audit = audit;
    }

    // ---------------- USERS ----------------
    @GetMapping("/users")
    public Map<String, Object> users(Authentication auth,
                                     @RequestParam(defaultValue = "") String query,
                                     @RequestParam(required = false) String status,
                                     @RequestParam(required = false) String role,
                                     @RequestParam(defaultValue = "0") int page,
                                     @RequestParam(defaultValue = "20") int size) {
        AppUser admin = authorization.requireAdmin(auth);
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid user page");
        }

        String q = query.trim().toLowerCase(Locale.ROOT);
        String statusFilter = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        String roleFilter = role == null || role.isBlank() ? null : role.trim().toUpperCase(Locale.ROOT);

        var pageable = PageRequest.of(page, size, Sort.by("id"));
        var result = pageable.getOffset() < DIRECTORY_WINDOW_OFFSET
                ? userRepo.searchForAdministration(q, statusFilter, roleFilter, pageable)
                : new PageImpl<>(userRepo.administrationWindow(q, statusFilter, roleFilter, size, pageable.getOffset()),
                        pageable, userRepo.administrationCount(q, statusFilter, roleFilter));
        var items = result.getContent().stream().map(this::toUserItem).toList();
        audit.disclosure(admin.getId(), Action.USER_LIST_READ, null);
        return Map.of("items", items, "page", page, "size", size,
                "totalItems", result.getTotalElements(), "totalPages", result.getTotalPages());
    }

    @GetMapping("/users/{id}")
    public Map<String, Object> getUser(Authentication auth, @PathVariable Long id) {
        AppUser admin = authorization.requireAdmin(auth);
        AppUser u = userRepo.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        var item = toUserItem(u);
        audit.disclosure(admin.getId(), Action.USER_DETAIL_READ, id);
        return item;
    }

    @PatchMapping("/users/{id}/role")
    @Transactional
    public Map<String, Object> setRole(Authentication auth,
                                       @PathVariable Long id,
                                       @RequestBody(required = false) Map<String, String> body) {
        AppUser admin = authorization.requireMainAdmin(auth);
        String role = body != null ? body.get("role") : null;
        if (!"STUDENT".equals(role) && !"ADMIN".equals(role)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported role");
        }
        if (id == AdminAuthorization.MAIN_ADMIN_ID) {
            throw new AccessDeniedException("Main administrator membership is protected");
        }
        AppUser u = authorization.requireSensitiveWriteTarget(auth, id, userRepo);
        requireOpenAccount(u);
        boolean grant = "ADMIN".equals(role);
        if (grant && !meetsAdminMembershipRequirements(u)) {
            throw new UserMutationConflict("ADMIN_MEMBERSHIP_INELIGIBLE");
        }
        long previous = u.getCredentialVersion();
        String from = u.getRole();
        u.changeRole(role);
        // Flush the role before the approval trigger advances the locked account's versions.
        userRepo.saveAndFlush(u);
        boolean membershipChanged = authorization.changeMembership(auth, id, grant);
        long version = userRepo.lockAccountState(id).orElseThrow().getCredentialVersion();
        audit.mutation(admin.getId(), Action.ACCOUNT_ROLE_CHANGE, id, null,
                State.known(from), State.known(role), null, !role.equals(from));
        if (membershipChanged) {
            audit.mutation(admin.getId(), grant ? Action.STAFF_APPROVAL_GRANT : Action.STAFF_APPROVAL_REVOKE,
                    id, null, null, null, null, true);
        }
        if (version != previous) {
            SecurityNotice.publish(events, SecurityNotice.Template.STAFF_ROLE_CHANGED, u);
            events.publishEvent(new AccountRevocation(id, version));
        }

        return Map.of("ok", true, "eligibleForAdminAccess", authorization.eligibleForAdminAccess(u),
                "meetsAdminMembershipRequirements", meetsAdminMembershipRequirements(u));
    }

    @PatchMapping("/users/{id}/status")
    @Transactional
    public Map<String, Object> setStatus(Authentication auth,
                                         @PathVariable Long id,
                                         @RequestBody(required = false) Map<String, String> body) {
        AppUser admin = authorization.requireAdmin(auth);

        String status = body != null ? body.get("status") : null;
        if (status == null || !ALLOWED_STATUSES.contains(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported status");
        }
        if (admin.getId().equals(id) && !"ACTIVE".equals(status)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot restrict your own administrator account");
        }
        AppUser u = authorization.requireWriteTarget(auth, id, userRepo);
        AdminAuthorization.requireStatusAuthority(admin.getId(), id, u.getRole());
        requireOpenAccount(u);
        long previous = u.getCredentialVersion();
        String from = u.getStatus();
        u.changeStatus(status);
        userRepo.save(u);
        audit.mutation(admin.getId(), Action.ACCOUNT_STATUS_CHANGE, id, null,
                State.known(from), State.known(status), null, u.getCredentialVersion() != previous);
        if (u.getCredentialVersion() != previous) {
            SecurityNotice.status(events, id, u.getCredentialVersion(), from, status,
                    u.isEmailVerified() ? u.getSignInEmail() : null);
            InboxEvent.status(events, id, u.getCredentialVersion(), from, status);
            events.publishEvent(AccountRevocation.of(u));
        }

        return Map.of("ok", true, "eligibleForAdminAccess", authorization.eligibleForAdminAccess(u),
                "meetsAdminMembershipRequirements", meetsAdminMembershipRequirements(u));
    }

    private static void requireOpenAccount(AppUser user) {
        if ("DELETED".equals(user.getStatus())) throw new UserMutationConflict("ACCOUNT_DELETED");
    }

    private static boolean meetsAdminMembershipRequirements(AppUser user) {
        return "ACTIVE".equals(user.getStatus()) && "LOCAL".equals(user.getAuthProvider())
                && user.isEmailVerified() && !user.isIdentityHeld() && user.getPasswordHash() != null;
    }

    @ExceptionHandler(UserMutationConflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, String> handleUserMutationConflict(UserMutationConflict conflict) {
        return Map.of("code", conflict.getMessage());
    }

    private static final class UserMutationConflict extends RuntimeException {
        private UserMutationConflict(String code) { super(code); }
    }

    private Map<String, Object> toUserItem(AppUser u) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", u.getId());
        item.put("name", u.getName());
        item.put("email", u.getEmail());
        item.put("role", AdminAuthorization.roleOf(u));
        item.put("eligibleForAdminAccess", authorization.eligibleForAdminAccess(u));
        item.put("meetsAdminMembershipRequirements", meetsAdminMembershipRequirements(u));
        item.put("status", u.getStatus());
        item.put("authProvider", u.getAuthProvider());
        item.put("createdAt", u.getCreatedAt());
        item.put("lastActiveAt", u.getLastActiveAt());
        return item;
    }
}

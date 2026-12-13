package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.security.AccountRevocation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

@RestController
@RequestMapping("/api/admin")
public class AdminController {
    private static final Set<String> ALLOWED_STATUSES = Set.of("ACTIVE", "TEMP_BLOCKED", "BANNED");

    private final AppUserRepository userRepo;
    private final AdminAuthorization authorization;
    @Autowired private ApplicationEventPublisher events;

    public AdminController(AppUserRepository userRepo, AdminAuthorization authorization) {
        this.userRepo = userRepo;
        this.authorization = authorization;
    }

    // ---------------- USERS ----------------
    @GetMapping("/users")
    public Map<String, Object> users(Authentication auth,
                                     @RequestParam(defaultValue = "") String query,
                                     @RequestParam(required = false) String status,
                                     @RequestParam(required = false) String role) {
        authorization.requireAdmin(auth);

        String q = query.trim().toLowerCase(Locale.ROOT);
        String statusFilter = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        String roleFilter = role == null || role.isBlank() ? null : role.trim().toUpperCase(Locale.ROOT);

        List<AppUser> all = userRepo.findAll();

        var items = all.stream()
                .filter(u -> q.isBlank()
                        || (u.getName() != null && u.getName().toLowerCase(Locale.ROOT).contains(q))
                        || (u.getEmail() != null && u.getEmail().toLowerCase(Locale.ROOT).contains(q)))
                .filter(u -> statusFilter == null || statusFilter.equals(u.getStatus()))
                .filter(u -> roleFilter == null || roleFilter.equals(u.getRole()))
                .sorted(Comparator.comparing(AppUser::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(this::toUserItem)
                .toList();

        return Map.of("items", items);
    }

    @GetMapping("/users/{id}")
    public Map<String, Object> getUser(Authentication auth, @PathVariable Long id) {
        authorization.requireAdmin(auth);
        AppUser u = userRepo.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        return toUserItem(u);
    }

    @PatchMapping("/users/{id}/role")
    @Transactional
    public Map<String, Object> setRole(Authentication auth,
                                       @PathVariable Long id,
                                       @RequestBody(required = false) Map<String, String> body) {
        AppUser admin = authorization.requireAdmin(auth);

        String role = body != null ? body.get("role") : null;
        if (!"STUDENT".equals(role) && !"ADMIN".equals(role)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported role");
        }
        if (admin.getId().equals(id) && !"ADMIN".equals(role)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot remove your own administrator role");
        }
        AppUser u = authorization.requireWriteTarget(auth, id, userRepo);
        if ("DELETED".equals(u.getStatus())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Account is closed");
        long previous = u.getCredentialVersion();
        u.changeRole(role);
        userRepo.save(u);
        if (u.getCredentialVersion() != previous) events.publishEvent(AccountRevocation.of(u));

        return Map.of("ok", true, "eligibleForAdminAccess", authorization.eligibleForAdminAccess(u));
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
        if ("DELETED".equals(u.getStatus())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Account is closed");
        long previous = u.getCredentialVersion();
        u.changeStatus(status);
        userRepo.save(u);
        if (u.getCredentialVersion() != previous) events.publishEvent(AccountRevocation.of(u));

        return Map.of("ok", true, "eligibleForAdminAccess", authorization.eligibleForAdminAccess(u));
    }

    private Map<String, Object> toUserItem(AppUser u) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", u.getId());
        item.put("name", u.getName());
        item.put("email", u.getEmail());
        item.put("role", u.getRole());
        item.put("eligibleForAdminAccess", authorization.eligibleForAdminAccess(u));
        item.put("status", u.getStatus());
        item.put("authProvider", u.getAuthProvider());
        item.put("createdAt", u.getCreatedAt());
        item.put("lastActiveAt", u.getLastActiveAt());
        return item;
    }
}

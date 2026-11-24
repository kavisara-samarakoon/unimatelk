package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import com.unimatelk.service.AdminAuthorization;
import org.springframework.security.core.Authentication;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final AppUserRepository userRepo;

    private final AdminAuthorization authorization;

    public AdminController(AppUserRepository userRepo, AdminAuthorization authorization) {
        this.userRepo = userRepo;
        this.authorization = authorization;
    }

    // ---------------- USERS ----------------
    @GetMapping("/users")
    public Map<String, Object> users(Authentication auth,
                                     @RequestParam(defaultValue = "") String query) {
        authorization.requireAdmin(auth);

        String q = query.trim().toLowerCase();
        List<AppUser> all = userRepo.findAll();

        var items = all.stream()
                .filter(u -> q.isBlank()
                        || (u.getName() != null && u.getName().toLowerCase().contains(q))
                        || (u.getEmail() != null && u.getEmail().toLowerCase().contains(q)))
                .map(u -> Map.of(
                        "id", u.getId(),
                        "name", u.getName(),
                        "email", u.getEmail(),
                        "role", u.getRole(),
                        "status", u.getStatus()
                ))
                .toList();

        return Map.of("items", items);
    }

    @PatchMapping("/users/{id}/role")
    public Map<String, Object> setRole(Authentication auth,
                                       @PathVariable Long id,
                                       @RequestBody Map<String, String> body) {
        authorization.requireAdmin(auth);

        String role = body.get("role");
        if (!"STUDENT".equals(role) && !"ADMIN".equals(role)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported role");
        }
        AppUser u = userRepo.findById(id).orElseThrow();
        u.setRole(role);
        userRepo.save(u);

        return Map.of("ok", true);
    }

    @PatchMapping("/users/{id}/status")
    public Map<String, Object> setStatus(Authentication auth,
                                         @PathVariable Long id,
                                         @RequestBody Map<String, String> body) {
        authorization.requireAdmin(auth);

        String status = body.get("status");
        AppUser u = userRepo.findById(id).orElseThrow();
        u.setStatus(status);
        userRepo.save(u);

        return Map.of("ok", true);
    }
}

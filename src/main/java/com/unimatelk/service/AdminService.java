package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;

@Service
public class AdminService {

    private final AppUserRepository userRepo;

    public AdminService(AppUserRepository userRepo) {
        this.userRepo = userRepo;
    }

    /**
     * Apply moderation action to a user.
     * Supported actions: NO_ACTION, TEMP_BLOCK, TEMP_BLOCKED, BAN, UNBLOCK.
     */
    @Transactional
    public void applyModerationAction(Long userId, String action, String note) {
        if (userId == null) return;
        String normalized = (action == null || action.isBlank())
                ? "NO_ACTION"
                : action.trim().toUpperCase(Locale.ROOT);

        String targetStatus = switch (normalized) {
            case "TEMP_BLOCK", "TEMP_BLOCKED" -> "TEMP_BLOCKED";
            case "BAN" -> "BANNED";
            case "UNBLOCK" -> "ACTIVE";
            case "NO_ACTION" -> null;
            default -> throw new IllegalArgumentException("Unsupported moderation action: " + normalized);
        };

        if (targetStatus != null) {
            AppUser user = userRepo.lockById(userId)
                    .or(() -> userRepo.findById(userId))
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
            user.setStatus(targetStatus);
            userRepo.save(user);
        }
    }
}

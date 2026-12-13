package com.unimatelk.api;

import com.unimatelk.notification.NotificationInbox;
import com.unimatelk.service.CurrentUserService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/notifications")
public class NotificationsController {
    private final NotificationInbox inbox;
    private final CurrentUserService current;

    NotificationsController(NotificationInbox inbox, CurrentUserService current) {
        this.inbox = inbox;
        this.current = current;
    }

    @GetMapping
    public ResponseEntity<NotificationInbox.Page> list(Authentication auth,
                                                       @RequestParam(defaultValue = "9223372036854775807") long before,
                                                       @RequestParam(defaultValue = "20") int size) {
        var owner = current.requireUser(auth);
        if (before < 1 || size < 1 || size > 50) return ResponseEntity.badRequest().build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(inbox.page(owner.getId(), before, size));
    }

    @GetMapping("/unread")
    public ResponseEntity<Map<String, Long>> unread(Authentication auth) {
        long owner = current.requireUser(auth).getId();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("unreadCount", inbox.unread(owner)));
    }

    @PostMapping("/{id}/read")
    public ResponseEntity<Void> markRead(Authentication auth, @PathVariable long id) {
        inbox.markRead(current.evidence(auth), id);
        return ResponseEntity.noContent().build();
    }
}

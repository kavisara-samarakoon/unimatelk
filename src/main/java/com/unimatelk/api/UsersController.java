package com.unimatelk.api;

import com.unimatelk.audit.AuditEvent.Action;
import com.unimatelk.audit.PrivilegedAudit;
import com.unimatelk.domain.AppUser;
import com.unimatelk.service.AdminAuthorization;
import com.unimatelk.service.CurrentUserService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@RestController
@RequestMapping("/api/users")
public class UsersController {

    private final CurrentUserService current;
    private final AdminAuthorization authorization;
    private final PrivilegedAudit audit;

    @PersistenceContext
    private EntityManager em;

    public UsersController(CurrentUserService current, AdminAuthorization authorization, PrivilegedAudit audit) {
        this.current = current;
        this.authorization = authorization;
        this.audit = audit;
    }

    public record UserPublicDto(
            Long id,
            String name,
            String pictureUrl,
            String campus,
            String faculty,
            String degree,
            Integer yearOfStudy,
            String bio
    ) {}

    private static String s(Object o) { return o == null ? null : String.valueOf(o); }
    private static Integer i(Object o) { return o == null ? null : ((Number) o).intValue(); }

    @GetMapping("/{id}")
    public UserPublicDto getUser(Authentication auth, @PathVariable Long id) {
        AppUser me = current.requireUser(auth);

        List<?> urows = em.createNativeQuery("""
                SELECT id, name, picture_url, status
                FROM users
                WHERE id = ?
                LIMIT 1
                """)
                .setParameter(1, id)
                .getResultList();

        if (urows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
        }

        Object[] u = (Object[]) urows.get(0);
        Long userId = ((Number) u[0]).longValue();
        String name = s(u[1]);
        String pictureUrl = s(u[2]);
        String status = s(u[3]);
        if ("DELETED".equals(status)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");

        boolean isMe = me.getId().equals(userId);
        boolean peerCanView = isMe || ("ACTIVE".equals(status) && !blocked(me.getId(), userId));
        if (!peerCanView && !authorization.isApprovedAdmin(auth, me)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
        }
        List<?> prows = em.createNativeQuery("""
                SELECT campus, faculty, degree, year_of_study, bio
                FROM profiles
                WHERE user_id = ?
                LIMIT 1
                """)
                .setParameter(1, userId)
                .getResultList();

        String campus = null, faculty = null, degree = null, bio = null;
        Integer year = null;

        if (!prows.isEmpty()) {
            Object[] p = (Object[]) prows.get(0);
            campus = s(p[0]);
            faculty = s(p[1]);
            degree = s(p[2]);
            year = i(p[3]);
            bio = s(p[4]);
        }

        if (!peerCanView) audit.disclosure(me.getId(), Action.USER_SUMMARY_EXCEPTION_READ, userId);
        return new UserPublicDto(userId, name, pictureUrl, campus, faculty, degree, year, bio);
    }

    private boolean blocked(long viewerId, long targetId) {
        Number blockCount = (Number) em.createNativeQuery("""
                SELECT COUNT(*)
                FROM blocks
                WHERE (blocker_user_id = ? AND blocked_user_id = ?)
                   OR (blocker_user_id = ? AND blocked_user_id = ?)
                """)
                .setParameter(1, viewerId)
                .setParameter(2, targetId)
                .setParameter(3, targetId)
                .setParameter(4, viewerId)
                .getSingleResult();
        return blockCount != null && blockCount.longValue() > 0;
    }
}

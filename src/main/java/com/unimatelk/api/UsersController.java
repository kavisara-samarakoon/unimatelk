package com.unimatelk.api;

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

    @PersistenceContext
    private EntityManager em;

    public UsersController(CurrentUserService current, AdminAuthorization authorization) {
        this.current = current;
        this.authorization = authorization;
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
        boolean isAdmin = authorization.isApprovedAdmin(auth, me);
        if (!isMe && !isAdmin) {
            if (!"ACTIVE".equals(status)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
            }
            Number blockCount = (Number) em.createNativeQuery("""
                    SELECT COUNT(*)
                    FROM blocks
                    WHERE (blocker_user_id = ? AND blocked_user_id = ?)
                       OR (blocker_user_id = ? AND blocked_user_id = ?)
                    """)
                    .setParameter(1, me.getId())
                    .setParameter(2, userId)
                    .setParameter(3, userId)
                    .setParameter(4, me.getId())
                    .getSingleResult();
            if (blockCount != null && blockCount.longValue() > 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found");
            }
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

        return new UserPublicDto(userId, name, pictureUrl, campus, faculty, degree, year, bio);
    }
}

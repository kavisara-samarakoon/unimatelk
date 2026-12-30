package com.unimatelk.api;

import com.unimatelk.service.CurrentUserService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/my/prefs")
public class MyPreferencesController {

    private final CurrentUserService current;

    @PersistenceContext
    private EntityManager em;

    public MyPreferencesController(CurrentUserService current) {
        this.current = current;
    }

    /**
     * Ensure preferences row exists.
     * IMPORTANT: This is a write (INSERT), so it must run inside a transaction.
     */
    private void ensureRow(Long userId) {
        em.createNativeQuery("""
                INSERT INTO preferences (user_id)
                VALUES (?)
                ON DUPLICATE KEY UPDATE user_id = user_id
                """)
                .setParameter(1, userId)
                .executeUpdate();
    }

    private static Integer i(Object o) { return o == null ? null : ((Number) o).intValue(); }

    private static Boolean bool(Object o) {
        if (o == null) return null;
        if (o instanceof Boolean b) return b;
        if (o instanceof Number n) return n.intValue() != 0;
        return Boolean.parseBoolean(String.valueOf(o));
    }

    public record PrefsDto(
            Integer sleepSchedule,
            Integer cleanliness,
            Integer noiseTolerance,
            Integer guests,
            Boolean smokingOk,
            Boolean drinkingOk,
            Integer introvert
    ) {}

    public static final class PrefsReq {
        // Jackson calls a setter for a supplied JSON property, including an explicit null.
        private final Set<String> supplied = new HashSet<>();

        @Min(1) @Max(5) private Integer sleepSchedule;
        @Min(1) @Max(5) private Integer cleanliness;
        @Min(1) @Max(5) private Integer noiseTolerance;
        @Min(1) @Max(5) private Integer guests;
        private Boolean smokingOk;
        private Boolean drinkingOk;
        @Min(1) @Max(5) private Integer introvert;

        public void setSleepSchedule(Integer value) {
            supplied.add("sleep_schedule");
            sleepSchedule = value;
        }

        public void setCleanliness(Integer value) {
            supplied.add("cleanliness");
            cleanliness = value;
        }

        public void setNoiseTolerance(Integer value) {
            supplied.add("noise_tolerance");
            noiseTolerance = value;
        }

        public void setGuests(Integer value) {
            supplied.add("guests");
            guests = value;
        }

        public void setSmokingOk(Boolean value) {
            supplied.add("smoking_ok");
            smokingOk = value;
        }

        public void setDrinkingOk(Boolean value) {
            supplied.add("drinking_ok");
            drinkingOk = value;
        }

        public void setIntrovert(Integer value) {
            supplied.add("introvert");
            introvert = value;
        }
    }

    @GetMapping
    @Transactional
    public PrefsDto get(Authentication auth) {
        return read(current.requireWriter(auth).getId());
    }

    private PrefsDto read(Long userId) {
        List<?> rows = em.createNativeQuery("""
                SELECT sleep_schedule, cleanliness, noise_tolerance, guests,
                       CASE WHEN smoking_ok IN (0, 1) THEN smoking_ok END,
                       CASE WHEN drinking_ok IN (0, 1) THEN drinking_ok END, introvert
                FROM preferences
                WHERE user_id = ?
                LIMIT 1
                """)
                .setParameter(1, userId)
                .getResultList();

        if (rows.isEmpty()) return new PrefsDto(null, null, null, null, null, null, null);

        Object[] r = (Object[]) rows.get(0);
        return new PrefsDto(
                i(r[0]), i(r[1]), i(r[2]), i(r[3]),
                bool(r[4]), bool(r[5]),
                i(r[6])
        );
    }

    @PutMapping
    @Transactional
    public PrefsDto save(Authentication auth, @Valid @RequestBody PrefsReq req) {
        Long userId = current.requireWriter(auth).getId();
        if (req.sleepSchedule != null || req.cleanliness != null || req.noiseTolerance != null
                || req.guests != null || req.smokingOk != null || req.drinkingOk != null
                || req.introvert != null) {
            ensureRow(userId);
        }

        updateIfSupplied(req, userId, "sleep_schedule", req.sleepSchedule);
        updateIfSupplied(req, userId, "cleanliness", req.cleanliness);
        updateIfSupplied(req, userId, "noise_tolerance", req.noiseTolerance);
        updateIfSupplied(req, userId, "guests", req.guests);
        updateIfSupplied(req, userId, "smoking_ok", req.smokingOk);
        updateIfSupplied(req, userId, "drinking_ok", req.drinkingOk);
        updateIfSupplied(req, userId, "introvert", req.introvert);

        return read(userId);
    }

    private void updateIfSupplied(PrefsReq req, Long userId, String column, Object value) {
        if (!req.supplied.contains(column)) return;

        // Column names come from the fixed calls above. Bind values and skip unchanged rows.
        em.createNativeQuery("""
                UPDATE preferences SET %1$s=?1 WHERE user_id=?2 AND NOT (%1$s <=> ?1)
                """.formatted(column))
                .setParameter(1, value)
                .setParameter(2, userId)
                .executeUpdate();
    }
}

package com.unimatelk.api;

import com.unimatelk.domain.AppUser;
import com.unimatelk.service.CurrentUserService;
import com.unimatelk.service.StorageService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

@RestController
@RequestMapping("/api/my/profile")
public class MyProfileController {

    private final CurrentUserService currentUserService;

    @PersistenceContext
    private EntityManager em;

    private final StorageService storage;

    public MyProfileController(CurrentUserService currentUserService, StorageService storage) {
        this.currentUserService = currentUserService;
        this.storage = storage;
    }

    /**
     * IMPORTANT:
     * Don't mention optional columns here (like contact_visible/faculty),
     * because some DBs may not have them yet.
     * We only create the row using columns that exist in the base schema.
     */
    private void ensureProfileRow(Long userId) {
        // Use ON DUPLICATE KEY UPDATE instead of INSERT IGNORE (more explicit)
        em.createNativeQuery("""
                INSERT INTO profiles (user_id, campus, degree, year_of_study, gender, gender_preference)
                VALUES (?, '', '', 1, '', '')
                ON DUPLICATE KEY UPDATE user_id = user_id
                """)
                .setParameter(1, userId)
                .executeUpdate();
    }

    private Object[] loadUserRow(Long userId) {
        List<?> rows = em.createNativeQuery("""
                SELECT name, picture_url
                FROM users
                WHERE id = ?
                LIMIT 1
                """)
                .setParameter(1, userId)
                .getResultList();
        if (rows.isEmpty()) return null;
        return (Object[]) rows.get(0);
    }

    private static String s(Object o) { return o == null ? null : String.valueOf(o); }
    private static Integer i(Object o) { return o == null ? null : ((Number) o).intValue(); }

    private static boolean b(Object o) {
        if (o == null) return false;
        if (o instanceof Boolean bb) return bb;
        if (o instanceof Number nn) return nn.intValue() != 0;
        return Boolean.parseBoolean(String.valueOf(o));
    }

    private static boolean isUnknownColumn(Exception e) {
        String msg = String.valueOf(e.getMessage());
        return msg.contains("Unknown column") || msg.contains("unknown column");
    }

    /**
     * Loads profile row with FALLBACKS, so even if some optional columns are missing
     * (faculty/contact_visible/cover_photo_path/etc.), the endpoint still works.
     */
    private Object[] loadProfileRowSafe(Long userId) {
        // Attempt 1: full schema
        try {
            List<?> rows = em.createNativeQuery("""
                    SELECT campus, faculty, degree, year_of_study, gender, gender_preference, move_in_month,
                           bio, profile_photo_path, cover_photo_path, contact_visible, phone, facebook_url, instagram_url,
                           whatsapp_number, contact_email, x_url, share_whatsapp, share_contact_email, share_x
                    FROM profiles
                    WHERE user_id = ?
                    LIMIT 1
                    """)
                    .setParameter(1, userId)
                    .getResultList();
            if (rows.isEmpty()) return null;
            return (Object[]) rows.get(0);
        } catch (Exception e) {
            if (!isUnknownColumn(e)) throw e;
        }

        // Attempt 2: without faculty + contact_visible
        try {
            List<?> rows = em.createNativeQuery("""
                    SELECT campus, degree, year_of_study, gender, gender_preference, move_in_month,
                           bio, profile_photo_path, cover_photo_path, phone, facebook_url, instagram_url
                    FROM profiles
                    WHERE user_id = ?
                    LIMIT 1
                    """)
                    .setParameter(1, userId)
                    .getResultList();
            if (rows.isEmpty()) return null;

            Object[] r = (Object[]) rows.get(0);
            // Expand to match "full" shape by inserting null/false for missing fields
            return new Object[] {
                    r[0],          // campus
                    null,          // faculty (missing)
                    r[1],          // degree
                    r[2],          // year_of_study
                    r[3],          // gender
                    r[4],          // gender_preference
                    r[5],          // move_in_month
                    r[6],          // bio
                    r[7],          // profile_photo_path
                    r[8],          // cover_photo_path
                    0,             // contact_visible (missing -> false)
                    r[9],          // phone
                    r[10],         // facebook_url
                    r[11]          // instagram_url
            };
        } catch (Exception e) {
            if (!isUnknownColumn(e)) throw e;
        }

        // Attempt 3: very old schema fallback (no photo columns either)
        List<?> rows = em.createNativeQuery("""
                SELECT campus, degree, year_of_study, gender, gender_preference, move_in_month,
                       bio, phone, facebook_url, instagram_url
                FROM profiles
                WHERE user_id = ?
                LIMIT 1
                """)
                .setParameter(1, userId)
                .getResultList();

        if (rows.isEmpty()) return null;

        Object[] r = (Object[]) rows.get(0);
        return new Object[] {
                r[0],     // campus
                null,     // faculty
                r[1],     // degree
                r[2],     // year_of_study
                r[3],     // gender
                r[4],     // gender_preference
                r[5],     // move_in_month
                r[6],     // bio
                null,     // profile_photo_path
                null,     // cover_photo_path
                0,        // contact_visible
                r[7],     // phone
                r[8],     // facebook_url
                r[9]      // instagram_url
        };
    }

    // ✅ GET must be transactional because ensureProfileRow writes
    @GetMapping
    @Transactional
    public ProfileDtos.MyProfile getMyProfile(Authentication auth) {
        AppUser me = currentUserService.requireUser(auth);
        Long userId = me.getId();

        ensureProfileRow(userId);

        Object[] urow = loadUserRow(userId);
        if (urow == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "User not found");

        String name = s(urow[0]);
        String userPicture = s(urow[1]);

        Object[] p = loadProfileRowSafe(userId);
        if (p == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Profile row missing");
        }

        String campus = s(p[0]);
        String faculty = s(p[1]);
        String degree = s(p[2]);
        Integer yearOfStudy = i(p[3]);
        String gender = s(p[4]);
        String genderPreference = s(p[5]);
        String moveInMonth = s(p[6]);
        String bio = s(p[7]);
        String profilePhotoPath = s(p[8]);
        String coverPhotoPath = s(p[9]);
        boolean contactVisible = b(p[10]);
        String phone = s(p[11]);
        String facebookUrl = s(p[12]);
        String instagramUrl = s(p[13]);
        boolean hasNewContacts = p.length > 14;

        if (profilePhotoPath == null) profilePhotoPath = userPicture;

        return new ProfileDtos.MyProfile(
                userId, name,
                campus, faculty, degree, yearOfStudy,
                gender, genderPreference, moveInMonth,
                bio,
                profilePhotoPath,
                coverPhotoPath,
                contactVisible,
                phone,
                facebookUrl,
                instagramUrl,
                hasNewContacts ? s(p[14]) : null,
                hasNewContacts ? s(p[15]) : null,
                hasNewContacts ? s(p[16]) : null,
                hasNewContacts && b(p[17]),
                hasNewContacts && b(p[18]),
                hasNewContacts && b(p[19])
        );
    }

    private static String normalizeContact(Map<String, String> errors, String field, String value,
                                           UnaryOperator<String> normalize, String message) {
        if (value == null) return null;
        if (value.isBlank() && !ProfileContactValues.hasControls(value)) return null;
        String normalized = normalize.apply(value);
        if (normalized == null) errors.put(field, message);
        return normalized;
    }

    private void updateNewContacts(Long userId, ProfileDtos.UpsertProfileRequest req) {
        if (req.whatsappNumber() == null && req.contactEmail() == null && req.xUrl() == null
                && req.shareWhatsapp() == null && req.shareContactEmail() == null && req.shareX() == null) return;

        Map<String, String> errors = new LinkedHashMap<>();
        String whatsapp = normalizeContact(errors, "whatsappNumber", req.whatsappNumber(), ProfileContactValues::whatsapp,
                "Enter a WhatsApp number with a country code, such as +94 77 123 4567.");
        String email = normalizeContact(errors, "contactEmail", req.contactEmail(), ProfileContactValues::email,
                "Enter a valid email address, such as name@example.com.");
        String xUrl = normalizeContact(errors, "xUrl", req.xUrl(), ProfileContactValues::xUrl,
                "Enter an HTTPS profile URL from x.com or twitter.com.");
        if (!errors.isEmpty()) throw new ProfileContactValues.InvalidContacts(errors);

        // The existing ensureProfileRow write holds this row's lock for the entire save.
        Object[] previous = (Object[]) em.createNativeQuery("""
                SELECT whatsapp_number, contact_email, x_url, share_whatsapp, share_contact_email, share_x
                FROM profiles WHERE user_id = ? FOR UPDATE
                """).setParameter(1, userId).getSingleResult();
        var nextWhatsapp = new ProfileContactValues.Value(s(previous[0]), b(previous[3]))
                .update(req.whatsappNumber(), whatsapp, req.shareWhatsapp());
        var nextEmail = new ProfileContactValues.Value(s(previous[1]), b(previous[4]))
                .update(req.contactEmail(), email, req.shareContactEmail());
        var nextX = new ProfileContactValues.Value(s(previous[2]), b(previous[5]))
                .update(req.xUrl(), xUrl, req.shareX());
        em.createNativeQuery("""
                UPDATE profiles SET whatsapp_number = ?, contact_email = ?, x_url = ?,
                    share_whatsapp = ?, share_contact_email = ?, share_x = ?
                WHERE user_id = ?
                """)
                .setParameter(1, nextWhatsapp.value())
                .setParameter(2, nextEmail.value())
                .setParameter(3, nextX.value())
                .setParameter(4, nextWhatsapp.shared())
                .setParameter(5, nextEmail.shared())
                .setParameter(6, nextX.shared())
                .setParameter(7, userId)
                .executeUpdate();
    }

    @PutMapping
    @Transactional
    public ProfileDtos.MyProfile updateMyProfile(Authentication auth,
                                                 @Valid @RequestBody ProfileDtos.UpsertProfileRequest req) {
        AppUser me = currentUserService.requireUser(auth);
        ProfileContactValues.validateSocialLinks(req);
        Long userId = me.getId();

        // Keep lock acquisition order consistent (users -> profiles) when updating name.
        if (req.name() != null && !req.name().isBlank()) {
            em.createNativeQuery("UPDATE users SET name = ? WHERE id = ?")
                    .setParameter(1, req.name().trim())
                    .setParameter(2, userId)
                    .executeUpdate();
        }

        ensureProfileRow(userId);

        updateNewContacts(userId, req);

        if (req.campus() != null) {
            em.createNativeQuery("UPDATE profiles SET campus = ? WHERE user_id = ?")
                    .setParameter(1, req.campus().trim())
                    .setParameter(2, userId)
                    .executeUpdate();
        }

        // faculty might not exist in some schemas -> ignore only if it's "unknown column"
        if (req.faculty() != null) {
            try {
                em.createNativeQuery("UPDATE profiles SET faculty = ? WHERE user_id = ?")
                        .setParameter(1, req.faculty().trim())
                        .setParameter(2, userId)
                        .executeUpdate();
            } catch (Exception e) {
                if (!isUnknownColumn(e)) throw e;
            }
        }

        if (req.degree() != null) {
            em.createNativeQuery("UPDATE profiles SET degree = ? WHERE user_id = ?")
                    .setParameter(1, req.degree().trim())
                    .setParameter(2, userId)
                    .executeUpdate();
        }

        if (req.yearOfStudy() != null) {
            em.createNativeQuery("UPDATE profiles SET year_of_study = ? WHERE user_id = ?")
                    .setParameter(1, req.yearOfStudy())
                    .setParameter(2, userId)
                    .executeUpdate();
        }

        if (req.gender() != null) {
            em.createNativeQuery("UPDATE profiles SET gender = ? WHERE user_id = ?")
                    .setParameter(1, req.gender().trim())
                    .setParameter(2, userId)
                    .executeUpdate();
        }

        if (req.genderPreference() != null) {
            em.createNativeQuery("UPDATE profiles SET gender_preference = ? WHERE user_id = ?")
                    .setParameter(1, req.genderPreference().trim())
                    .setParameter(2, userId)
                    .executeUpdate();
        }

        if (req.moveInMonth() != null) {
            em.createNativeQuery("UPDATE profiles SET move_in_month = ? WHERE user_id = ?")
                    .setParameter(1, req.moveInMonth().trim())
                    .setParameter(2, userId)
                    .executeUpdate();
        }

        if (req.bio() != null) {
            em.createNativeQuery("UPDATE profiles SET bio = ? WHERE user_id = ?")
                    .setParameter(1, req.bio().trim())
                    .setParameter(2, userId)
                    .executeUpdate();
        }

        if (req.phone() != null) {
            em.createNativeQuery("UPDATE profiles SET phone = ? WHERE user_id = ?")
                    .setParameter(1, req.phone().trim())
                    .setParameter(2, userId)
                    .executeUpdate();
        }

        if (req.facebookUrl() != null) {
            em.createNativeQuery("UPDATE profiles SET facebook_url = ? WHERE user_id = ?")
                    .setParameter(1, req.facebookUrl().trim())
                    .setParameter(2, userId)
                    .executeUpdate();
        }

        if (req.instagramUrl() != null) {
            em.createNativeQuery("UPDATE profiles SET instagram_url = ? WHERE user_id = ?")
                    .setParameter(1, req.instagramUrl().trim())
                    .setParameter(2, userId)
                    .executeUpdate();
        }

        if (req.contactVisible() != null) {
            try {
                em.createNativeQuery("UPDATE profiles SET contact_visible = ? WHERE user_id = ?")
                        .setParameter(1, req.contactVisible() ? 1 : 0)
                        .setParameter(2, userId)
                        .executeUpdate();
            } catch (Exception e) {
                if (!isUnknownColumn(e)) throw e;
            }
        }

        return getMyProfile(auth);
    }

    @PostMapping("/photo")
    @Transactional
    public Map<String, String> uploadProfilePhoto(Authentication auth,
                                                  @RequestParam(value = "file", required = false) MultipartFile file,
                                                  @RequestParam(value = "image", required = false) MultipartFile image,
                                                  @RequestParam(value = "photo", required = false) MultipartFile photo) {
        AppUser me = currentUserService.requireUser(auth);
        Long userId = me.getId();
        MultipartFile selected = file != null ? file : (image != null ? image : photo);
        String urlPath = storage.storeLegacyProfileImage(userId, selected);

        ensureProfileRow(userId);
        // Retain the existing compatibility fallback for older profile schemas.
        try {
            em.createNativeQuery("UPDATE profiles SET profile_photo_path = ? WHERE user_id = ?")
                    .setParameter(1, urlPath)
                    .setParameter(2, userId)
                    .executeUpdate();
        } catch (Exception exception) {
            if (!isUnknownColumn(exception)) throw exception;
        }
        em.createNativeQuery("UPDATE users SET picture_url = ? WHERE id = ?")
                .setParameter(1, urlPath)
                .setParameter(2, userId)
                .executeUpdate();
        return Map.of("url", urlPath);
    }
}

package com.unimatelk.service;

import com.unimatelk.domain.AppUser;
import com.unimatelk.recovery.RecoveryLimits;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
@Transactional(readOnly = true)
public class StudentDirectory {
    private static final int PAGE_SIZE = 12;
    private static final int LAST_PAGE = 19;
    private static final Pattern PUBLIC_ID = Pattern.compile("ULK(?:-[0-9A-F]{4}){5}|ULK[0-9A-F]{20}", Pattern.CASE_INSENSITIVE);
    // The database-side target check trims the same ASCII control and space range as String.trim().
    private static final String GENDER_PADDING = "^[\\x{0000}-\\x{0020}]+|[\\x{0000}-\\x{0020}]+$";
    private static final String VISIBLE_PEERS = """
            SELECT u.id, u.name, p.campus, p.degree, p.profile_photo_path
            FROM user_public_ids i JOIN users u ON u.id = i.user_id
            JOIN profiles p ON p.user_id = u.id
            WHERE u.id <> :viewer AND u.status = 'ACTIVE' AND NOT u.identity_hold
              AND (:enforcing = FALSE OR (u.email_verified_at IS NOT NULL
                   AND BINARY u.verified_email = BINARY u.sign_in_email))
              AND NOT EXISTS (SELECT 1 FROM blocks b
                  WHERE b.blocker_user_id = :viewer AND b.blocked_user_id = u.id)
              AND NOT EXISTS (SELECT 1 FROM blocks b
                  WHERE b.blocker_user_id = u.id AND b.blocked_user_id = :viewer)
            """;

    private final JdbcClient jdbc;
    private final RecoveryLimits lookups = new RecoveryLimits(Clock.systemUTC(), 60_000, 1_200, 1_200, 1, 30);

    public StudentDirectory(JdbcClient jdbc) { this.jdbc = jdbc; }

    public String ownId(AppUser viewer) {
        return jdbc.sql("SELECT HEX(public_id) FROM user_public_ids WHERE user_id = :viewer")
                .param("viewer", viewer.getId()).query(String.class).optional().map(StudentDirectory::format)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "UniMateLK ID is unavailable."));
    }

    public SearchResult discover(AppUser viewer, String publicId, String keyword, int page) {
        if (!lookups.admit("directory", null, viewer.getId())) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many searches. Wait a minute and try again.");
        }
        if ((publicId == null) == (keyword == null)) throw badRequest("Choose an ID or keyword search.");
        if (publicId != null) {
            if (page != 0) throw badRequest("An ID lookup has only one page.");
            var match = cards(peers(viewer, " AND i.public_id = UNHEX(:id)")
                    .param("id", normalize(publicId))).optional()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No available profile matches that UniMateLK ID."));
            return new SearchResult(List.of(match), 0, false);
        }
        String term = keyword.strip();
        if (term.length() < 3 || term.length() > 100 || page < 0 || page > LAST_PAGE) {
            throw badRequest("Enter 3 to 100 characters and use the available search pages.");
        }
        String gender = jdbc.sql("SELECT gender FROM profiles WHERE user_id = :viewer")
                .param("viewer", viewer.getId()).query(String.class).optional()
                .map(RoommateEligibility::declaredGender).orElse(null);
        if (gender == null) return new SearchResult(List.of(), page, false);

        String pattern = "%" + term.toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        var rows = cards(peers(viewer, """
                 AND CAST(UPPER(REGEXP_REPLACE(p.gender, :padding, '')) AS BINARY) = CAST(:gender AS BINARY)
                 AND (LOWER(u.name) LIKE :pattern ESCAPE '!' OR LOWER(p.campus) LIKE :pattern ESCAPE '!'
                      OR LOWER(p.degree) LIKE :pattern ESCAPE '!' OR LOWER(p.bio) LIKE :pattern ESCAPE '!')
                 ORDER BY u.name, u.id LIMIT :limit OFFSET :offset
                """).param("padding", GENDER_PADDING).param("gender", gender)
                .param("pattern", pattern).param("limit", PAGE_SIZE + 1).param("offset", page * PAGE_SIZE)).list();
        return new SearchResult(rows.subList(0, Math.min(rows.size(), PAGE_SIZE)), page,
                page < LAST_PAGE && rows.size() > PAGE_SIZE);
    }

    private JdbcClient.StatementSpec peers(AppUser viewer, String condition) {
        return jdbc.sql(VISIBLE_PEERS + condition).param("viewer", viewer.getId())
                .param("enforcing", ProfileVisibility.enforcing(viewer));
    }

    private static JdbcClient.MappedQuerySpec<Card> cards(JdbcClient.StatementSpec statement) {
        return statement.query((row, number) -> new Card(row.getLong("id"), row.getString("name"),
                row.getString("campus"), row.getString("degree"), row.getString("profile_photo_path")));
    }

    private static String normalize(String value) {
        String id = value.strip();
        if (!PUBLIC_ID.matcher(id).matches()) throw badRequest("Enter a complete UniMateLK ID.");
        return id.substring(3).replace("-", "").toUpperCase(Locale.ROOT);
    }

    private static String format(String hex) {
        return "ULK-" + hex.substring(0, 4) + "-" + hex.substring(4, 8) + "-" + hex.substring(8, 12)
                + "-" + hex.substring(12, 16) + "-" + hex.substring(16);
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    public record Card(long userId, String name, String campus, String degree, String profilePhotoPath) {}
    public record SearchResult(List<Card> items, int page, boolean hasNext) {}
}

package com.unimatelk.recovery;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import com.unimatelk.security.LocalPasswordPolicy;
import com.unimatelk.service.AdminAuthorization;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

public class RecoveryTokens {
    // A 32-byte unpadded Base64URL encoding has exactly 43 characters; the final two bits are zero.
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{42}[AEIMQUYcgkosw048]");
    private static final Pattern BCRYPT = Pattern.compile("\\$2[aby]\\$(0[4-9]|[12][0-9]|3[01])\\$[./A-Za-z0-9]{53}");
    private final AppUserRepository users;
    private final AdminAuthorization admin;
    private final Clock clock;
    private final Duration ttl;
    private final SecureRandom random = new SecureRandom();
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();

    RecoveryTokens(AppUserRepository users, AdminAuthorization admin, Clock clock, Duration ttl) {
        this.users = users;
        this.admin = admin;
        this.clock = clock;
        this.ttl = ttl;
    }

    @Transactional
    public Optional<Delivery> issue(String email, Instant requestedAt) {
        var account = users.lockForRecoveryByEmail(email).orElse(null);
        var expiry = requestedAt.plus(ttl);
        if (!eligible(account) || !expiry.isAfter(clock.instant())
                || (account.getCredentialsChangedAt() != null && !requestedAt.isAfter(account.getCredentialsChangedAt()))
                || (account.getResetTokenExpiresAt() != null && !expiry.isAfter(account.getResetTokenExpiresAt()))) {
            return Optional.empty();
        }
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        account.setResetTokenDigest(digest(token));
        account.setResetTokenExpiresAt(expiry);
        users.flush();
        return Optional.of(new Delivery(account.getEmail(), token));
    }

    @Transactional
    public long consume(String token, String password) {
        if (token == null || !TOKEN.matcher(token).matches()) throw invalidToken();
        LocalPasswordPolicy.requireNewPassword(password);
        String digest = digest(token);
        var account = users.lockForResetByDigest(digest).orElse(null);
        var now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        if (!eligible(account) || !digest.equals(account.getResetTokenDigest())
                || account.getResetTokenExpiresAt() == null || !account.getResetTokenExpiresAt().isAfter(now)) {
            throw invalidToken();
        }
        String passwordHash = encoder.encode(password);
        account.replacePassword(passwordHash, clock.instant().truncatedTo(ChronoUnit.MILLIS));
        users.flush();
        return account.getId();
    }

    private boolean eligible(AppUser account) {
        return account != null && "LOCAL".equals(account.getAuthProvider())
                && "ACTIVE".equals(account.getStatus()) && "STUDENT".equals(account.getRole())
                && !admin.isApprovedAccountId(account.getId()) && account.getPasswordHash() != null
                && BCRYPT.matcher(account.getPasswordHash()).matches();
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    private static ResponseStatusException invalidToken() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid or expired reset link.");
    }

    record Delivery(String email, String token) {
        @Override public String toString() { return "Password recovery delivery"; }
    }
}

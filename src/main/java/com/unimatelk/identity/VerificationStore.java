package com.unimatelk.identity;

import com.unimatelk.domain.AppUser;
import com.unimatelk.repo.AppUserRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

@Service
@ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
public class VerificationStore {
    enum Purpose { ENROLL, MIGRATE }
    private static final int MAX_ADDRESSES = 20_000;
    private final JdbcClient jdbc;
    private final AppUserRepository users;
    private final IdentityRegistrationLock registration;
    private final ReenrollmentHolds holds;

    public VerificationStore(JdbcClient jdbc, AppUserRepository users, IdentityRegistrationLock registration,
                             ReenrollmentHolds holds) {
        this.jdbc = jdbc;
        this.users = users;
        this.registration = registration;
        this.holds = holds;
    }

    long issuanceGeneration() { return registration.generation(); }

    /** Worker only. The transaction has committed when the worker receives an issued link. */
    @Transactional(timeout = 5)
    public Optional<Delivery> issue(String email, Purpose purpose, long generation) {
        if (registration.lock() != generation) return Optional.empty();
        if (purpose == Purpose.ENROLL && holds.blocks(email, null)) return Optional.empty();
        jdbc.sql("""
                DELETE FROM auth_verification_address WHERE last_issued_at IS NULL
                    OR last_issued_at < UTC_TIMESTAMP(3) - INTERVAL 25 HOUR
                ORDER BY last_issued_at LIMIT 64
                """).update();

        if (lockAddress(email).isEmpty()) {
            if (jdbc.sql("SELECT COUNT(*) FROM auth_verification_address").query(Integer.class).single()
                    >= MAX_ADDRESSES) return Optional.empty();
            jdbc.sql("INSERT INTO auth_verification_address (email) VALUES (?)").param(email).update();
        }

        var account = lockAccount(email).orElse(null);
        if (purpose == Purpose.ENROLL && account != null) return Optional.empty();
        if (purpose == Purpose.MIGRATE && !eligible(account)) return Optional.empty();

        var family = lockFamily(email, purpose).orElseGet(() -> {
            jdbc.sql("INSERT INTO auth_verification_family (email, purpose, account_id, baseline_version) VALUES (?, ?, ?, ?)")
                    .params(email, purpose.name(), account == null ? null : account.getId(),
                            account == null ? null : account.getCredentialVersion()).update();
            return lockFamily(email, purpose).orElseThrow();
        });
        if (family.completed() || !matchesAccount(family, account)) return Optional.empty();

        jdbc.sql("DELETE FROM auth_verification_challenge WHERE family_id = ? AND expires_at <= UTC_TIMESTAMP(3)")
                .param(family.id()).update();
        var occupied = jdbc.sql("SELECT slot FROM auth_verification_challenge WHERE family_id = ? FOR UPDATE")
                .param(family.id()).query(Integer.class).list();
        int slot = freeSlot(occupied);
        if (slot == 0) return Optional.empty();

        // This conditional update uses the database clock and holds the address lock through commit.
        if (jdbc.sql("""
                UPDATE auth_verification_address SET last_issued_at = UTC_TIMESTAMP(3)
                WHERE email = ? AND (last_issued_at IS NULL OR last_issued_at <= UTC_TIMESTAMP(3) - INTERVAL 60 SECOND)
                """).param(email).update() == 0) return Optional.empty();

        String token = VerificationTokens.create();
        jdbc.sql("""
                INSERT INTO auth_verification_challenge (digest, family_id, slot, issued_at, expires_at)
                VALUES (?, ?, ?, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3) + INTERVAL 24 HOUR)
                """).params(VerificationTokens.digest(token), family.id(), slot).update();
        return Optional.of(new Delivery(email, purpose, token));
    }

    @Transactional(timeout = 5)
    public void releaseUnsubmitted(Delivery delivery) {
        registration.lock();
        if (lockAddress(delivery.email()).isEmpty()) return;
        lockAccount(delivery.email());
        var family = lockFamily(delivery.email(), delivery.purpose());
        family.ifPresent(value -> jdbc.sql("""
                DELETE FROM auth_verification_challenge WHERE digest = ? AND family_id = ? AND consumed_at IS NULL
                """).params(VerificationTokens.digest(delivery.token()), value.id()).update());
    }

    @Transactional(timeout = 5)
    public void enroll(String token, String name, String passwordHash) {
        var challenge = lockChallenge(token, Purpose.ENROLL);
        if (challenge.account() != null || holds.blocks(challenge.email(), null)) throw invalid();
        Instant now = Instant.now();
        var account = new AppUser();
        account.setEmail(challenge.email());
        account.setName(name);
        account.setAuthProvider("LOCAL");
        account.setRole("STUDENT");
        account.setStatus("ACTIVE");
        account.setCreatedAt(now);
        account.setLastActiveAt(now);
        account.setPasswordHash(passwordHash);
        account.verifyMailbox(challenge.email(), now);
        users.saveAndFlush(account);
        consume(challenge);
    }

    Optional<AppUser> lockAccount(String email) {
        return jdbc.sql("SELECT id FROM users WHERE sign_in_email = ? FOR UPDATE").param(email)
                .query(Long.class).optional().flatMap(users::lockById);
    }

    Optional<String> lockAddress(String email) {
        return jdbc.sql("SELECT email FROM auth_verification_address WHERE email = ? FOR UPDATE")
                .param(email).query(String.class).optional();
    }

    private Optional<Family> lockFamily(String email, Purpose purpose) {
        return jdbc.sql("""
                SELECT id, account_id, baseline_version, completed_at IS NOT NULL AS completed
                FROM auth_verification_family WHERE email = ? AND purpose = ? FOR UPDATE
                """).params(email, purpose.name()).query((rs, index) -> new Family(rs.getLong("id"),
                rs.getObject("account_id", Long.class), rs.getLong("baseline_version"), rs.getBoolean("completed"))).optional();
    }

    Challenge lockChallenge(String token, Purpose purpose) {
        if (!VerificationTokens.valid(token)) throw invalid();
        registration.lock();
        byte[] digest = VerificationTokens.digest(token);
        String email = jdbc.sql("""
                SELECT f.email FROM auth_verification_challenge c JOIN auth_verification_family f ON c.family_id = f.id
                WHERE c.digest = ? AND f.purpose = ?
                """).params(digest, purpose.name()).query(String.class).optional().orElseThrow(VerificationStore::invalid);
        lockAddress(email).orElseThrow(VerificationStore::invalid);
        var account = lockAccount(email).orElse(null);
        var family = lockFamily(email, purpose).orElseThrow(VerificationStore::invalid);
        if (family.completed() || !matchesAccount(family, purpose == Purpose.ENROLL ? null : account)) throw invalid();

        long familyId = jdbc.sql("""
                SELECT family_id FROM auth_verification_challenge
                WHERE digest = ? AND family_id = ? AND consumed_at IS NULL AND expires_at > UTC_TIMESTAMP(3)
                FOR UPDATE
                """).params(digest, family.id()).query(Long.class).optional().orElseThrow(VerificationStore::invalid);
        return new Challenge(email, account, familyId, digest);
    }

    void consume(Challenge challenge) {
        jdbc.sql("UPDATE auth_verification_challenge SET consumed_at = UTC_TIMESTAMP(3) WHERE digest = ?")
                .param(challenge.digest()).update();
        jdbc.sql("DELETE FROM auth_verification_challenge WHERE family_id = ? AND digest <> ?")
                .params(challenge.familyId(), challenge.digest()).update();
        jdbc.sql("UPDATE auth_verification_family SET completed_at = UTC_TIMESTAMP(3) WHERE id = ?")
                .param(challenge.familyId()).update();
    }

    boolean eligible(AppUser account) {
        return account != null && !account.isIdentityHeld() && !account.isEmailVerified()
                && account.getResetTokenDigest() == null && account.getResetTokenExpiresAt() == null
                && "LOCAL".equals(account.getAuthProvider()) && "STUDENT".equals(account.getRole())
                && "ACTIVE".equals(account.getStatus()) && jdbc.sql("""
                SELECT b.account_id FROM auth_migration_baseline b
                JOIN auth_identity_cutover c ON c.id = 1
                WHERE b.account_id = ? AND b.email = ? AND b.baseline_version = ?
                    AND b.completed_at IS NULL AND c.enforcement_at IS NOT NULL AND b.captured_at >= c.enforcement_at
                    AND EXISTS (SELECT 1 FROM auth_legacy_recovery_barrier r
                        WHERE r.account_id = b.account_id AND r.cleared_at >= c.enforcement_at AND b.captured_at >= r.cleared_at)
                FOR UPDATE OF b
                """).params(account.getId(), account.getSignInEmail(), account.getCredentialVersion())
                .query(Long.class).optional().isPresent();
    }

    static int freeSlot(List<Integer> occupied) {
        return IntStream.rangeClosed(1, 4).filter(slot -> !occupied.contains(slot)).findFirst().orElse(0);
    }

    private static boolean matchesAccount(Family family, AppUser account) {
        return account == null ? family.accountId() == null : account.getId().equals(family.accountId())
                && account.getCredentialVersion() == family.baselineVersion();
    }

    static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid, expired or incomplete verification.");
    }

    private record Family(long id, Long accountId, long baselineVersion, boolean completed) {}
    record Challenge(String email, AppUser account, long familyId, byte[] digest) {}
    record Delivery(String email, Purpose purpose, String token) {
        @Override public String toString() { return "Verification delivery"; }
    }
}

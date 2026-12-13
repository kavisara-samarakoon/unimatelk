package com.unimatelk.repo;

import com.unimatelk.domain.AppUser;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {

    interface AccountState {
        String getStatus();
        long getCredentialVersion();
        String getEmail();
        String getRole();
        String getAuthProvider();
        String getGoogleIssuer();
        String getGoogleSubject();
        Number getIdentityHold();
        Number getEmailVerified();
        Number getRoommateSeeking();
    }

    String ACCOUNT_STATE = """
            select status, credential_version as credentialVersion, email, role,
                auth_provider as authProvider, google_issuer as googleIssuer, google_subject as googleSubject,
                (identity_hold + 0) as identityHold, IF(email_verified_at is not null and verified_email = sign_in_email, 1, 0) as emailVerified,
                (roommate_seeking + 0) as roommateSeeking
            from users where id = :id
            """;

    @Query("""
            select u from AppUser u
            where (:query = '' or locate(:query, lower(u.name)) > 0 or locate(:query, lower(u.email)) > 0)
                and (:status is null or u.status = :status)
                and (:role is null or u.role = :role)
            """)
    Page<AppUser> searchForAdministration(String query, String status, String role, Pageable page);

    Optional<AppUser> findByEmail(String email);

    Optional<AppUser> findBySignInEmail(String email);

    Optional<AppUser> findByEmailIgnoreCase(String email);

    boolean existsByEmailIgnoreCase(String email);

    Optional<AppUser> findByGoogleIssuerAndGoogleSubject(String issuer, String subject);

    /** Fill verification state without merging a detached account over concurrent profile or moderation changes. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = """
            UPDATE users SET verified_email = :email, email_verified_at = :verifiedAt,
                email_verification_method = 'MAILBOX', account_row_version = account_row_version + 1
            WHERE id = :id AND google_issuer = :issuer AND google_subject = :subject AND sign_in_email = :email
                AND auth_provider = 'GOOGLE' AND status = 'ACTIVE' AND identity_hold = FALSE AND email_verified_at IS NULL
            """, nativeQuery = true)
    void verifyBoundGoogleMailbox(@Param("id") long id, @Param("issuer") String issuer,
                                  @Param("subject") String subject, @Param("email") String email,
                                  @Param("verifiedAt") Instant verifiedAt);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from AppUser u where u.id = :id")
    Optional<AppUser> lockById(@Param("id") Long id);

    @Query(value = ACCOUNT_STATE + " for update", nativeQuery = true)
    Optional<AccountState> lockAccountState(@Param("id") long id);

    /** The caller holds the account row lock and has validated the live student session. */
    @Modifying
    @Query(value = """
            UPDATE users SET roommate_seeking = :seeking, account_row_version = account_row_version + 1
            WHERE id = :id
            """, nativeQuery = true)
    void updateRoommateSeeking(@Param("id") long id, @Param("seeking") boolean seeking);

    /** The caller holds the account lock and uses the current status and version from that lock. */
    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE users
            SET status = :status, credential_version = :nextVersion, account_row_version = account_row_version + 1,
                reset_token_digest = NULL, reset_digest_expires_at = NULL
            WHERE id = :id AND BINARY status = :priorStatus AND credential_version = :priorVersion
            """, nativeQuery = true)
    int changeLockedStatus(long id, String priorStatus, long priorVersion, String status, long nextVersion);

    @Modifying(flushAutomatically = true)
    @Query(value = """
            UPDATE users SET credential_version=:nextVersion, account_row_version=account_row_version+1,
                reset_token_digest=NULL, reset_digest_expires_at=NULL
            WHERE id=:id AND credential_version=:previousVersion
            """, nativeQuery = true)
    int advanceStaffVersion(long id, long previousVersion, long nextVersion);

    @Query(value = ACCOUNT_STATE + " for share", nativeQuery = true)
    Optional<AccountState> shareAccountState(@Param("id") long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from AppUser u where u.email = :email")
    Optional<AppUser> lockForRecoveryByEmail(@Param("email") String email);

    @Query("select u.id from AppUser u where u.signInEmail = :email")
    Optional<Long> findRecoveryIdBySignInEmail(@Param("email") String email);

    @Query("select u.id from AppUser u where u.resetTokenDigest = :digest")
    Optional<Long> findRecoveryIdByDigest(@Param("digest") String digest);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from AppUser u where u.resetTokenDigest = :digest")
    Optional<AppUser> lockForResetByDigest(@Param("digest") String digest);
}

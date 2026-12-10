package com.unimatelk.repo;

import com.unimatelk.domain.AppUser;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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
    }

    String ACCOUNT_STATE = """
            select status, credential_version as credentialVersion, email, role,
                auth_provider as authProvider, google_issuer as googleIssuer, google_subject as googleSubject,
                (identity_hold + 0) as identityHold, IF(email_verified_at is not null and verified_email = sign_in_email, 1, 0) as emailVerified
            from users where id = :id
            """;

    Optional<AppUser> findByEmail(String email);

    Optional<AppUser> findBySignInEmail(String email);

    Optional<AppUser> findByEmailIgnoreCase(String email);

    boolean existsByEmailIgnoreCase(String email);

    Optional<AppUser> findByGoogleIssuerAndGoogleSubject(String issuer, String subject);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from AppUser u where u.id = :id")
    Optional<AppUser> lockById(@Param("id") Long id);

    @Query(value = ACCOUNT_STATE + " for update", nativeQuery = true)
    Optional<AccountState> lockAccountState(@Param("id") long id);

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

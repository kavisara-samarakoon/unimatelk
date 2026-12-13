package com.unimatelk.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.unimatelk.security.AccountEvidence;
import jakarta.persistence.*;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "users",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_users_email", columnNames = {"email"})
        }
)
public class AppUser {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, length = 320)
    private String email;

    @JsonIgnore
    @Column(name = "sign_in_email", insertable = false, updatable = false, length = 320)
    private String signInEmail;

    @JsonIgnore
    @Column(name = "verified_email", length = 320)
    private String verifiedEmail;

    @JsonIgnore
    @Column(name = "email_verified_at")
    private Instant emailVerifiedAt;

    @JsonIgnore
    @Column(name = "email_verification_method", length = 20)
    private String emailVerificationMethod;

    @JsonIgnore
    @Column(name = "identity_hold", insertable = false, updatable = false)
    private boolean identityHold;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(name = "picture_url", length = 500)
    private String pictureUrl;

    @Column(nullable = false, length = 20)
    private String role; // STUDENT / ADMIN

    @Column(nullable = false, length = 20)
    private String status; // ACTIVE / TEMP_BLOCKED / BANNED

    @JsonIgnore
    @Column(name = "roommate_seeking", nullable = false, insertable = false, updatable = false)
    private boolean roommateSeeking = true;

    @JsonIgnore
    public boolean isRoommateSeeking() { return roommateSeeking; }

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "last_active_at")
    private Instant lastActiveAt;

    // ✅ NEW: local auth support
    @JsonIgnore
    @Column(name = "password_hash", length = 255)
    private String passwordHash; // null for Google-only accounts

    @Column(name = "auth_provider", length = 20)
    private String authProvider = "GOOGLE"; // GOOGLE or LOCAL

    @JsonIgnore
    @Column(name = "google_issuer", length = 64)
    private String googleIssuer;

    @JsonIgnore
    @Column(name = "google_subject", length = 255)
    private String googleSubject;

    // ✅ NEW: forgot/reset password support
    @JsonIgnore
    @Column(name = "reset_token_digest", length = 64)
    private String resetTokenDigest;

    @JsonIgnore
    @Column(name = "reset_digest_expires_at")
    private Instant resetTokenExpiresAt;

    @JsonIgnore
    @Column(name = "credential_version", nullable = false)
    private long credentialVersion;

    @JsonIgnore
    @Column(name = "credentials_changed_at")
    private Instant credentialsChangedAt;

    @Version
    @JsonIgnore
    @Column(name = "account_row_version", nullable = false)
    private Long accountRowVersion;

    @Transient
    @JsonIgnore
    private AccountEvidence authenticationEvidence;

    public long getCredentialVersion() { return credentialVersion; }
    public Instant getCredentialsChangedAt() { return credentialsChangedAt; }

    @JsonIgnore
    public long persistedRowVersion() { return accountRowVersion; }

    public String getSignInEmail() { return signInEmail; }

    @JsonIgnore
    public boolean isIdentityHeld() { return identityHold; }

    @JsonIgnore
    public boolean isEmailVerified() {
        return emailVerifiedAt != null && verifiedEmail != null && verifiedEmail.equals(signInEmail);
    }

    public void verifyMailbox(String normalizedEmail, Instant verifiedAt) {
        this.verifiedEmail = normalizedEmail;
        this.emailVerifiedAt = verifiedAt;
        this.emailVerificationMethod = "MAILBOX";
    }

    public void replacePassword(String passwordHash, Instant changedAt) {
        this.passwordHash = passwordHash;
        this.credentialsChangedAt = changedAt;
        revokeCredentials();
    }

    public void changeVerifiedEmail(String normalizedEmail, Instant changedAt) {
        this.email = normalizedEmail;
        verifyMailbox(normalizedEmail, changedAt);
        this.credentialsChangedAt = changedAt;
        revokeCredentials();
    }

    public void revokeCredentials() {
        this.credentialVersion = Math.incrementExact(this.credentialVersion);
        this.resetTokenDigest = null;
        this.resetTokenExpiresAt = null;
    }

    public AccountEvidence authenticationEvidence() { return authenticationEvidence; }
    public void attachAuthenticationEvidence(AccountEvidence evidence) { authenticationEvidence = evidence; }

    public AppUser() {}

    // ---------- getters/setters ----------
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public String getPictureUrl() { return pictureUrl; }
    public void setPictureUrl(String pictureUrl) { this.pictureUrl = pictureUrl; }

    public String getRole() { return role; }
    public void setRole(String role) { this.role = role; }

    public void changeRole(String role) {
        if (!Objects.equals(this.role, role)) revokeCredentials();
        this.role = role;
    }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public void changeStatus(String status) {
        if (!Objects.equals(this.status, status)) revokeCredentials();
        this.status = status;
    }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getLastActiveAt() { return lastActiveAt; }
    public void setLastActiveAt(Instant lastActiveAt) { this.lastActiveAt = lastActiveAt; }

    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }

    public String getAuthProvider() { return authProvider; }
    public void setAuthProvider(String authProvider) { this.authProvider = authProvider; }

    public String getGoogleIssuer() { return googleIssuer; }
    public void setGoogleIssuer(String googleIssuer) { this.googleIssuer = googleIssuer; }
    public String getGoogleSubject() { return googleSubject; }
    public void setGoogleSubject(String googleSubject) { this.googleSubject = googleSubject; }
    public String getResetTokenDigest() { return resetTokenDigest; }
    public void setResetTokenDigest(String digest) { this.resetTokenDigest = digest; }

    public Instant getResetTokenExpiresAt() { return resetTokenExpiresAt; }
    public void setResetTokenExpiresAt(Instant resetTokenExpiresAt) { this.resetTokenExpiresAt = resetTokenExpiresAt; }
}

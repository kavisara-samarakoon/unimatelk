package com.unimatelk.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

@Entity
@Table(name = "match_requests", uniqueConstraints = {
        @UniqueConstraint(name = "uk_match_from_to_purpose", columnNames = {"from_user_id", "to_user_id", "purpose"})
})
public class MatchRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(optional = false)
    @JoinColumn(name = "from_user_id", nullable = false)
    private AppUser fromUser;

    @ManyToOne(optional = false)
    @JoinColumn(name = "to_user_id", nullable = false)
    private AppUser toUser;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 8, updatable = false)
    private ConnectionPurpose purpose;

    @Column(nullable = false, length = 20)
    private String status = "PENDING"; // PENDING / ACCEPTED / REJECTED / CANCELLED

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at")
    private Instant updatedAt;

    protected MatchRequest() {}

    public MatchRequest(AppUser fromUser, AppUser toUser, ConnectionPurpose purpose) {
        this.fromUser = fromUser;
        this.toUser = toUser;
        this.purpose = java.util.Objects.requireNonNull(purpose);
    }

    public Long getId() { return id; }

    public AppUser getFromUser() { return fromUser; }

    public AppUser getToUser() { return toUser; }

    public ConnectionPurpose getPurpose() { return purpose; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}

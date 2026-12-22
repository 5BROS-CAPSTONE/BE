package com.fivebros.backend.auth;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import com.fivebros.backend.account.UserAccount;

@Entity
@Table(name = "auth_sessions")
public class AuthSession {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private UserAccount user;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant expiresAt;

    private Instant revokedAt;

    @Column(length = 64)
    private String refreshTokenHash;

    private Instant refreshExpiresAt;

    protected AuthSession() {}

    public AuthSession(
            UserAccount user, Instant createdAt, Instant expiresAt, String refreshTokenHash, Instant refreshExpiresAt) {
        this.id = UUID.randomUUID();
        this.user = user;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
        this.refreshTokenHash = refreshTokenHash;
        this.refreshExpiresAt = refreshExpiresAt;
    }

    /** Gia hạn phiên và thay refresh token, nên token cũ chỉ dùng được một lần. Mốc tối đa của phiên không đổi. */
    public void renew(Instant expiresAt, String refreshTokenHash) {
        this.expiresAt = expiresAt;
        this.refreshTokenHash = refreshTokenHash;
    }

    public boolean isRefreshableAt(Instant now) {
        return revokedAt == null && refreshExpiresAt != null && refreshExpiresAt.isAfter(now);
    }

    public boolean isActiveAt(Instant now) {
        return revokedAt == null && expiresAt.isAfter(now);
    }

    public UUID getId() {
        return id;
    }

    public UserAccount getUser() {
        return user;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getRefreshExpiresAt() {
        return refreshExpiresAt;
    }
}

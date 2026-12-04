package com.sskings.agendai.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** Uma sessão (3.5h1): um login num aparelho, com as rotações do refresh dele (a família do ADR-005). */
@Entity
@Table(name = "user_sessions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class UserSession {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(nullable = false, updatable = false, length = 80)
    private String device;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Setter
    @Column(name = "last_used_at", nullable = false)
    private Instant lastUsedAt;

    @Setter
    @Column(name = "revoked_at")
    private Instant revokedAt;

    UserSession(UUID userId, String device, Instant now) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.device = device;
        this.createdAt = now;
        this.lastUsedAt = now;
    }
}

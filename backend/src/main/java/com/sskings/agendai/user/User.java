package com.sskings.agendai.user;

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

@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User {

    @Id
    private UUID id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false, length = 150)
    private String email;

    @Column(name = "password_hash", nullable = false, length = 100)
    private String passwordHash;

    /** Logout e troca de senha incrementam: todo access token anterior para de valer na hora. */
    @Column(name = "token_version", nullable = false)
    private int tokenVersion;

    @Column(name = "failed_logins", nullable = false)
    private int failedLogins;

    @Column(name = "lock_count", nullable = false)
    private int lockCount;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    /** Quando o dono do e-mail confirmou o cadastro (3.5b). Sem isso a conta não entra. */
    @Column(name = "email_verified_at")
    private Instant emailVerifiedAt;

    /** Nome do negócio digitado no cadastro, à espera da confirmação: o estabelecimento nasce nela. */
    @Column(name = "pending_business_name", length = 100)
    private String pendingBusinessName;

    public User(String name, String email, String passwordHash, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.name = name;
        this.email = email;
        this.passwordHash = passwordHash;
        this.createdAt = createdAt;
    }

    public void revokeTokens() {
        tokenVersion++;
    }

    public boolean isEmailVerified() {
        return emailVerifiedAt != null;
    }
}

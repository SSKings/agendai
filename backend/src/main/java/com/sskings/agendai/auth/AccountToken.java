package com.sskings.agendai.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Token de conta mandado por e-mail (V15, V16): no banco só o SHA-256; uso único; validade curta por finalidade. */
@Entity
@Table(name = "account_tokens")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class AccountToken {

    /** Para que o token serve: um token de uma finalidade nunca vale para outra. Validade máxima conferida pelo banco. */
    enum Purpose {
        PASSWORD_RESET(Duration.ofMinutes(30)),
        EMAIL_VERIFY(Duration.ofHours(24)),
        EMAIL_CHANGE(Duration.ofHours(24));

        final Duration validity;

        Purpose(Duration validity) {
            this.validity = validity;
        }
    }

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 30)
    private Purpose purpose;

    @Column(name = "token_hash", nullable = false, updatable = false, length = 64)
    private String tokenHash;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Setter
    @Column(name = "used_at")
    private Instant usedAt;

    /** Só na troca de e-mail: o endereço novo, que vale quando o link (mandado a ele) for usado. */
    @Column(name = "new_email", updatable = false, length = 150)
    private String newEmail;

    /** Token novo desta finalidade, com a validade dela a partir de {@code now}. */
    static AccountToken issue(UUID userId, Purpose purpose, String tokenHash, Instant now) {
        return new AccountToken(userId, purpose, tokenHash, now, now.plus(purpose.validity));
    }

    /** Pedido de troca de e-mail: o token leva o endereço novo. */
    static AccountToken emailChange(UUID userId, String newEmail, String tokenHash, Instant now) {
        AccountToken t = issue(userId, Purpose.EMAIL_CHANGE, tokenHash, now);
        t.newEmail = newEmail;
        return t;
    }

    AccountToken(UUID userId, Purpose purpose, String tokenHash, Instant createdAt, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.purpose = purpose;
        this.tokenHash = tokenHash;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    /** Ainda vale: desta finalidade, nunca usado e dentro do prazo. */
    boolean usableFor(Purpose wanted, Instant now) {
        return purpose == wanted && usedAt == null && now.isBefore(expiresAt);
    }
}

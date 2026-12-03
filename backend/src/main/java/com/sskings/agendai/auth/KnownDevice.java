package com.sskings.agendai.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.Instant;
import java.util.UUID;

/** Aparelho em que a conta já entrou (V17): só o SHA-256 do cookie do aparelho. */
@Entity
@Table(name = "known_devices")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class KnownDevice {

    @Embeddable
    @Getter
    @EqualsAndHashCode
    @NoArgsConstructor(access = AccessLevel.PROTECTED)
    static class Key implements Serializable {
        @Column(name = "user_id")
        private UUID userId;
        @Column(name = "device_hash", length = 64)
        private String deviceHash;

        Key(UUID userId, String deviceHash) {
            this.userId = userId;
            this.deviceHash = deviceHash;
        }
    }

    @EmbeddedId
    private Key id;

    @Column(name = "first_seen", nullable = false, updatable = false)
    private Instant firstSeen;

    @Setter
    @Column(name = "last_seen", nullable = false)
    private Instant lastSeen;

    KnownDevice(UUID userId, String deviceHash, Instant now) {
        this.id = new Key(userId, deviceHash);
        this.firstSeen = now;
        this.lastSeen = now;
    }
}

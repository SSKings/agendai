package com.sskings.agendai.tenant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

/** Link antigo de um estabelecimento (V19): continua levando a ele e ninguém mais o toma. */
@Entity
@Table(name = "tenant_slug_aliases")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class SlugAlias {

    @Id
    private String slug;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    SlugAlias(String slug, UUID tenantId, Instant createdAt) {
        this.slug = slug;
        this.tenantId = tenantId;
        this.createdAt = createdAt;
    }
}

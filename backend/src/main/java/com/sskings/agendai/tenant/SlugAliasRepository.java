package com.sskings.agendai.tenant;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/** O RLS mostra só os do estabelecimento da transação. */
interface SlugAliasRepository extends JpaRepository<SlugAlias, String> {

    long countByTenantId(UUID tenantId);

    /** Filtrado pelo estabelecimento também na consulta (camada 2 do ADR-006), não só pelo RLS. */
    java.util.Optional<SlugAlias> findBySlugAndTenantId(String slug, UUID tenantId);
}

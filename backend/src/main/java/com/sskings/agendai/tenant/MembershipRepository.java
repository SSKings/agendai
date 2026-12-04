package com.sskings.agendai.tenant;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MembershipRepository extends JpaRepository<Membership, Membership.Key> {

    Optional<Membership> findByIdTenantIdAndIdUserId(UUID tenantId, UUID userId);

    /** É dono de algum estabelecimento (o RLS mostra as participações do próprio usuário). */
    @Query("select count(m) > 0 from Membership m where m.id.userId = :user and m.role = com.sskings.agendai.tenant.Role.OWNER")
    boolean ownsAny(@Param("user") UUID userId);

    /** Os donos do estabelecimento da transação (depois do guard: o RLS mostra as participações dele). */
    @Query("select m.id.userId from Membership m where m.id.tenantId = :tenant and m.role = com.sskings.agendai.tenant.Role.OWNER")
    List<UUID> ownersOf(@Param("tenant") UUID tenantId);

    /** "Meus estabelecimentos" numa consulta só (o RLS já restringe às participações do usuário). */
    @Query("""
            select new com.sskings.agendai.tenant.TenantService$TenantView(t.id, t.name, t.slug, t.timeZone, m.role, t.closingAt)
            from Membership m join Tenant t on t.id = m.id.tenantId
            where m.id.userId = :user order by m.joinedAt""")
    List<TenantService.TenantView> viewsOf(@Param("user") UUID userId);
}

package com.sskings.agendai.tenant;

import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.db.Audit;
import com.sskings.agendai.db.DbSession;
import com.sskings.agendai.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Quem manda no estabelecimento (3.5g1): sair da equipe, segundo dono e transferir a propriedade (tornar outro dono e
 * depois sair ou deixar de ser dono). Regra: todo estabelecimento tem pelo menos um dono — a checagem aqui roda depois
 * da trava de escrita do estabelecimento (duas saídas simultâneas não deixam ninguém); o banco garante também (V21).
 */
@Component
@RequiredArgsConstructor
public class Team {

    static final String LAST_OWNER = "Business needs another owner first";
    static final String OWNER_ACCOUNT = "Account is an owner of this business";
    static final String SOLE_OWNER = "Account is the only owner of a business";

    private final TenantAccess access;
    private final MembershipRepository memberships;
    private final TenantRepository tenants;
    private final DbSession db;
    private final Audit audit;

    /** Sai do estabelecimento (profissional, ou dono que não é o único). Os agendamentos e o profissional ficam. */
    @Transactional
    public void leave(UUID tenantId) {
        Membership m = access.member(tenantId);
        access.lock(tenantId);
        if (m.getRole() == Role.OWNER) requireAnotherOwner(tenantId);
        audit.record("team.member_left", tenantId, m.getId().userId());   // antes: depois de sair, o RLS já não deixa
        memberships.delete(m);
    }

    /** O dono passa a profissional (continua na equipe, com a agenda dele), se houver outro dono. */
    @Transactional
    public void stepDown(UUID tenantId) {
        access.owner(tenantId);
        requireAnotherOwner(tenantId);
        Membership m = memberships.findById(new Membership.Key(tenantId, CurrentUser.get().getId())).orElseThrow();
        m.changeRole(Role.PROFESSIONAL);
        audit.record("team.owner_stepped_down", tenantId, m.getId().userId());
    }

    /**
     * Torna dono a conta que já está na equipe (o dono chama, depois de achar o profissional dela). Já dono: nada muda.
     * Dentro de uma transação que já passou por {@link TenantAccess#owner}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void promote(UUID tenantId, UUID userId) {
        // a conta vinculada a um profissional sempre participa (FK composta de professionals.user_id, V5)
        Membership m = memberships.findById(new Membership.Key(tenantId, userId)).orElseThrow();
        if (m.getRole() == Role.OWNER) return;
        m.changeRole(Role.OWNER);
        audit.record("team.owner_added", tenantId, userId);
    }

    /**
     * O dono tira um profissional da equipe (nunca outro dono: esse sai ou deixa de ser dono por conta própria — um dono
     * não derruba o outro). Dentro de uma transação que já passou por {@link TenantAccess#owner}.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void remove(UUID tenantId, UUID userId) {
        Membership m = memberships.findById(new Membership.Key(tenantId, userId)).orElseThrow();
        if (m.getRole() == Role.OWNER) throw ApiException.conflict(OWNER_ACCOUNT);
        memberships.delete(m);   // a FK de professionals.user_id desfaz o vínculo no flush (antes de consulta ou commit)
        audit.record("team.member_removed", tenantId, userId);
    }

    /**
     * Antes de apagar a conta de quem está logado (3.5g2c): pega a trava de cada estabelecimento em que ela participa,
     * sempre na mesma ordem (dois apagamentos simultâneos com estabelecimentos em comum não se travam em ciclo; o
     * gatilho "pelo menos um dono" reentra nelas) e, já com a trava, relê a participação e os donos — o que mudou
     * enquanto esperava vale. Recusa (409) se ela for a única dona de algum que não esteja em encerramento: antes,
     * passe a propriedade ou peça o encerramento. Com a purga (que trava vários em outra ordem) pode haver um ciclo
     * raro: o PostgreSQL o desfaz e quem perde tenta de novo (503 aqui; a purga, na passada seguinte).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void releaseAccount() {
        UUID me = CurrentUser.get().getId();
        List<UUID> mine = memberships.viewsOf(me).stream().map(TenantService.TenantView::id).sorted().toList();
        for (UUID tenantId : mine) {
            db.enterTenant(tenantId);
            db.lockTenant(tenantId);
            if (memberships.findByIdTenantIdAndIdUserId(tenantId, me).isEmpty()) continue;   // tirada da equipe no meio
            List<UUID> owners = memberships.ownersOf(tenantId);
            if (owners.size() == 1 && owners.contains(me) && tenants.closingAtOf(tenantId).isEmpty()) {
                throw ApiException.conflict(SOLE_OWNER);
            }
            audit.record("team.member_left", tenantId, me);   // no log do estabelecimento (o ator vira nulo com a conta)
        }
    }

    /** As contas donas do estabelecimento (depois do guard). */
    @Transactional(propagation = Propagation.MANDATORY)
    public Set<UUID> owners(UUID tenantId) {
        return Set.copyOf(memberships.ownersOf(tenantId));
    }

    private void requireAnotherOwner(UUID tenantId) {
        if (memberships.ownersOf(tenantId).size() < 2) throw ApiException.conflict(LAST_OWNER);
    }
}

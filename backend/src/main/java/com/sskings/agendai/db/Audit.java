package com.sskings.agendai.db;

import com.sskings.agendai.common.ClientSource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.UUID;

/**
 * Log de auditoria das ações sensíveis (3.5f, V20): na mesma transação da ação (desfeita, some junto), pela função
 * {@code audit_write} — a API não lê nem apaga a tabela. Só ids, um código de ação ({@code area.acao}) e a rede de
 * origem truncada; nada de e-mail, nome ou conteúdo.
 */
@Component
public class Audit {

    @PersistenceContext
    private EntityManager em;

    /** Ação de quem está logado (o banco usa o usuário da transação como ator). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(String action, UUID tenantId, UUID targetId) {
        write(action, tenantId, targetId, null);
    }

    /**
     * Ação sobre a conta {@code actor} que não vem de quem está logado: pelo link do e-mail (redefinir senha, confirmar
     * e-mail — o navegador pode estar logado em outra conta) ou o bloqueio por tentativas erradas.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordFor(UUID actor, String action, UUID targetId) {
        write(action, null, targetId, actor);
    }

    private void write(String action, UUID tenantId, UUID targetId, UUID actor) {
        // nulos como texto vazio: o driver não infere o tipo de um parâmetro nulo
        em.createNativeQuery("SELECT audit_write(:act, CAST(NULLIF(:tenant, '') AS uuid), CAST(NULLIF(:target, '') AS uuid),"
                        + " NULLIF(:net, ''), CAST(NULLIF(:actor, '') AS uuid))")
                .setParameter("act", action)
                .setParameter("tenant", text(tenantId))
                .setParameter("target", text(targetId))
                .setParameter("net", text(network()))
                .setParameter("actor", text(actor))
                .getSingleResult();
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString();
    }

    /** Uma linha do log, como o dono a vê (sem nada além de ids e códigos). */
    public record Entry(String action, UUID actorId, UUID targetId, String network, java.time.Instant createdAt) {}

    /**
     * As mais recentes do estabelecimento da transação (até 200), só para o dono — a função confere o papel no
     * banco e devolve nada a quem não é dono.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public java.util.List<Entry> recent(int max) {
        @SuppressWarnings("unchecked")
        java.util.List<Object[]> rows = em.createNativeQuery(
                "SELECT action, actor_id, target_id, network, created_at FROM audit_recent(:max)")
                .setParameter("max", max).getResultList();
        return rows.stream().map(r -> new Entry((String) r[0], (UUID) r[1], (UUID) r[2], (String) r[3],
                toInstant(r[4]))).toList();
    }

    static java.time.Instant toInstant(Object v) {
        return v instanceof java.time.OffsetDateTime o ? o.toInstant() : (java.time.Instant) v;
    }

    /** A rede de quem fez o pedido (fora de uma requisição — job —, nenhuma). */
    static String network() {
        String net = RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a
                ? ClientSource.network(a.getRequest().getRemoteAddr()) : null;
        // o banco recusa (CHECK) o que não for endereço; um valor estranho não pode desfazer a ação auditada
        return net != null && net.matches("[0-9a-f.:/x]+") ? net : null;
    }
}

package com.sskings.agendai.notification;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/**
 * Grava o aviso na transação de quem o causou (ADR-003): se ela desfaz, o aviso some junto; se ela grava, o aviso sai
 * — mesmo com o RabbitMQ ou o provedor de e-mail fora do ar naquele momento. Só dentro de uma transação que já entrou
 * no estabelecimento (o RLS confere o {@code tenant_id}).
 */
@Component
@RequiredArgsConstructor
public class Outbox {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @PersistenceContext
    private EntityManager em;

    private final Clock clock;

    /** Um e-mail de texto puro. Devolve o id do evento (é o id da mensagem no RabbitMQ). */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID email(UUID tenantId, String to, String subject, String text) {
        UUID id = UUID.randomUUID();
        em.createNativeQuery("""
                        INSERT INTO outbox_events (id, tenant_id, type, payload, created_at)
                        VALUES (:id, :tenant, :type, cast(:payload as jsonb), :now)""")
                .setParameter("id", id)
                .setParameter("tenant", tenantId)
                .setParameter("type", Messaging.EMAIL)
                .setParameter("payload", JSON.writeValueAsString(Map.of("to", to, "subject", subject, "text", text)))
                .setParameter("now", clock.instant())
                .executeUpdate();
        return id;
    }

    /**
     * Um lembrete (e-mail de texto na fila dos lembretes, com o link de descadastro), gravado por um job do worker — sem estabelecimento na
     * sessão, o RLS recusaria o INSERT: pela função do banco ({@code outbox_enqueue}, V13), só executável pelo worker.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID reminderFromJob(UUID tenantId, String to, String subject, String text, String unsubscribe) {
        return (UUID) em.createNativeQuery("SELECT outbox_enqueue(:tenant, :type, cast(:payload as jsonb), :now)")
                .setParameter("tenant", tenantId)
                .setParameter("type", Messaging.REMINDER)
                .setParameter("payload", JSON.writeValueAsString(reminder(to, subject, text, unsubscribe)))
                .setParameter("now", clock.instant())
                .getSingleResult();
    }

    /** O conteúdo do lembrete; sem link de descadastro, o campo nem vai (a função do banco aceita os dois formatos). */
    static Map<String, String> reminder(String to, String subject, String text, String unsubscribe) {
        Map<String, String> m = new java.util.LinkedHashMap<>(Map.of("to", to, "subject", subject, "text", text));
        if (unsubscribe != null) m.put("unsubscribe", unsubscribe);
        return m;
    }
}

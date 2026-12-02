package com.sskings.agendai.booking;

import com.sskings.agendai.db.ClusterLock;
import com.sskings.agendai.notification.Outbox;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Lembretes por e-mail 24 h e 2 h antes do atendimento (papel worker, V13). A cada passada, lotes curtos: a função do
 * banco, com o relógio do banco, reivindica os vencidos (SKIP LOCKED: várias instâncias dividem o trabalho; a chave do
 * registro barra o mesmo lembrete duas vezes) e, na mesma transação, o aviso vai para o outbox, na fila dos lembretes
 * (um pico não atrasa os avisos de confirmação) — se ela desfaz, o lembrete volta para a fila. Pela página, quem
 * confirmou já dentro da janela não recebe (acabou de receber a confirmação). Só e-mail verificado recebe: o de quem
 * confirmou o código pela página ou, pelo painel, o do cadastro que já confirmou um código no estabelecimento — e-mail
 * só digitado não recebe nada. Ao fim, uma réplica por vez apaga o registro dos lembretes de atendimentos que
 * passaram há mais de 7 dias.
 */
@Slf4j
@Component
@ConditionalOnBooleanProperty(name = "agendai.jobs.enabled", matchIfMissing = true)
class Reminders {

    static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("EEEE, dd/MM 'às' HH:mm", Locale.forLanguageTag("pt-BR"));

    /** Um lembrete reivindicado: o necessário para o texto, nada mais. */
    record Due(UUID tenantId, String kind, String email, String customerName, Instant startsAt, String timeZone,
               String businessName, String serviceName, String professionalName, String businessSlug) {}

    @PersistenceContext
    private EntityManager em;

    static final String PURGE_LOCK = "lembretes.limpeza";

    private final TransactionTemplate tx;
    private final Outbox outbox;
    private final ClusterLock lock;
    private final Clock clock;
    private final int batch;
    private final int maxBatches;
    private final String publicUrl;

    Reminders(TransactionTemplate tx, Outbox outbox, ClusterLock lock, Clock clock,
              @Value("${agendai.reminders.batch:100}") int batch, @Value("${agendai.reminders.max-batches:20}") int maxBatches,
              @Value("${agendai.public-url}") String publicUrl) {
        this.tx = tx;
        this.outbox = outbox;
        this.lock = lock;
        this.clock = clock;
        this.batch = batch;
        this.maxBatches = maxBatches;
        this.publicUrl = publicUrl;
    }

    @Scheduled(fixedDelayString = "${agendai.reminders.every:PT1M}", initialDelayString = "${agendai.reminders.every:PT1M}")
    public int run() {
        int sent = 0;
        for (int i = 0; i < maxBatches; i++) {
            int[] r = tx.execute(s -> {
                List<Due> claimed = claim();
                int queued = 0;
                for (Due d : claimed) {
                    if (d.email() == null) continue;   // sem e-mail verificado (ou anonimizado): fica marcado
                    String when;
                    try {
                        when = when(d);
                    } catch (RuntimeException e) {     // um dado ruim (fuso) não trava a fila inteira para sempre
                        log.warn("Lembrete do estabelecimento {} sem texto ({}): pulado", d.tenantId(), e.getClass().getSimpleName());
                        continue;
                    }
                    String unsubscribe = unsubscribeUrl(d, link(d));
                    outbox.reminderFromJob(d.tenantId(), d.email(), subject(d), text(d, when, unsubscribe), unsubscribe);
                    queued++;
                }
                return new int[]{claimed.size(), queued};
            });
            sent += r[1];
            if (r[0] < batch) break;   // o lote inteiro (com os sem e-mail): incompleto, acabou
        }
        // a limpeza é tarefa única: uma réplica por vez (a reivindicação, por linha, dispensa trava)
        tx.executeWithoutResult(s -> {
            if (lock.tryLock(PURGE_LOCK)) {
                em.createNativeQuery("SELECT reminders_purge(:before, :max)")
                        .setParameter("before", clock.instant().minus(java.time.Duration.ofDays(7))).setParameter("max", 5000)
                        .getSingleResult();
            }
        });
        if (sent > 0) log.info("Lembretes enviados para o outbox: {}", sent);
        return sent;
    }

    @SuppressWarnings("unchecked")
    private List<Due> claim() {
        List<Object[]> rows = em.createNativeQuery("""
                        SELECT tenant_id, kind, email, customer_name, starts_at, time_zone, business_name, service_name, professional_name,
                               business_slug
                          FROM reminders_claim(:max)""")
                .setParameter("max", batch).getResultList();
        return rows.stream().map(r -> new Due((UUID) r[0], (String) r[1], (String) r[2], (String) r[3], instant(r[4]),
                (String) r[5], (String) r[6], (String) r[7], (String) r[8], (String) r[9])).toList();
    }

    /** Um link de descadastro novo para este lembrete (V14: só o hash fica no banco; o token vai só no e-mail). */
    private String link(Due d) {
        return (String) em.createNativeQuery("SELECT reminder_link(:tenant, :email)")
                .setParameter("tenant", d.tenantId()).setParameter("email", d.email()).getSingleResult();
    }

    /** Página do descadastro: o token no fragmento (não vai ao servidor nem fica no log do nginx; a página o envia). */
    String unsubscribeUrl(Due d, String token) {
        return com.sskings.agendai.common.PublicLinks.page(publicUrl, d.businessSlug(), "lembretes", token);
    }

    static Instant instant(Object value) {
        return value instanceof Instant i ? i : ((OffsetDateTime) value).toInstant();
    }

    static String when(Due d) {
        return WHEN.format(d.startsAt().atZone(ZoneId.of(d.timeZone())));
    }

    static String subject(Due d) {
        return ("2h".equals(d.kind()) ? "Seu atendimento é daqui a pouco — " : "Lembrete do seu agendamento — ") + d.businessName();
    }

    static String text(Due d, String when, String unsubscribe) {
        return """
                Olá, %s! %s em %s: %s com %s, %s.

                Para cancelar ou remarcar, use o seu link pessoal, que veio no e-mail de confirmação.

                Não quer mais lembretes de %s? %s
                """.formatted(d.customerName(), "2h".equals(d.kind()) ? "Seu atendimento é daqui a pouco" : "Lembrete do seu agendamento",
                d.businessName(), d.serviceName(), d.professionalName(), when, d.businessName(), unsubscribe);
    }
}

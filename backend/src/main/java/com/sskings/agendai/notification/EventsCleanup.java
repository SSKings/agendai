package com.sskings.agendai.notification;

import com.sskings.agendai.db.ClusterLock;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Limpeza dos eventos (papel worker, V11): publicados há mais de {@code outbox-keep} (o conteúdo já saiu na
 * publicação) e ids processados há mais de {@code processed-keep} (além do tempo em que o evento ainda pode voltar; o
 * banco ainda garante um piso de 1 e 10 dias). Lotes de até {@code batch} de cada, cada um numa transação curta, até
 * o lote vir incompleto ou chegar a {@code max-batches} — aí avisa que a limpeza não está acompanhando.
 * <p>
 * Sem a trava as funções já não apagariam a mesma linha duas vezes (SKIP LOCKED); com ela ({@link ClusterLock}), só uma
 * instância faz a passada e as outras não gastam o banco à toa.
 */
@Slf4j
@Component
@ConditionalOnBooleanProperty(name = "agendai.jobs.enabled", matchIfMissing = true)
public class EventsCleanup {

    static final String LOCK = "eventos.limpeza";

    /** {@code ran=false}: outra instância estava limpando. */
    public record Pass(boolean ran, int outbox, int processed) {}

    @PersistenceContext
    private EntityManager em;

    private final TransactionTemplate tx;
    private final ClusterLock lock;
    private final Clock clock;
    private final Duration outboxKeep;
    private final Duration processedKeep;
    private final int batch;
    private final int maxBatches;

    public EventsCleanup(TransactionTemplate tx, ClusterLock lock, Clock clock,
                         @Value("${agendai.cleanup.outbox-keep:P7D}") Duration outboxKeep,
                         @Value("${agendai.cleanup.processed-keep:P14D}") Duration processedKeep,
                         @Value("${agendai.cleanup.batch:5000}") int batch,
                         @Value("${agendai.cleanup.max-batches:20}") int maxBatches) {
        this.tx = tx;
        this.lock = lock;
        this.clock = clock;
        this.outboxKeep = outboxKeep;
        this.processedKeep = processedKeep;
        this.batch = batch;
        this.maxBatches = maxBatches;
    }

    @Scheduled(fixedDelayString = "${agendai.cleanup.every:PT1H}", initialDelayString = "${agendai.cleanup.every:PT1H}")
    public Pass run() {
        int outbox = 0;
        int processed = 0;
        for (int i = 0; i < maxBatches; i++) {
            int[] r = tx.execute(s -> {
                if (!lock.tryLock(LOCK)) return null;
                Instant now = clock.instant();
                return new int[]{purge("SELECT outbox_purge(:before, :max)", now.minus(outboxKeep)),
                        purge("SELECT processed_events_purge(:before, :max)", now.minus(processedKeep))};
            });
            if (r == null && i == 0) return new Pass(false, 0, 0);   // outra instância está limpando
            if (r == null) {   // outra instância continuou de onde esta parou
                log(outbox, processed);
                return new Pass(true, outbox, processed);
            }
            outbox += r[0];
            processed += r[1];
            if (r[0] < batch && r[1] < batch) {
                log(outbox, processed);
                return new Pass(true, outbox, processed);
            }
        }
        log(outbox, processed);
        log.warn("Limpeza dos eventos não acompanhou: {} lotes cheios nesta passada (suba agendai.cleanup.batch ou rode mais vezes)",
                maxBatches);
        return new Pass(true, outbox, processed);
    }

    private static void log(int outbox, int processed) {
        if (outbox > 0 || processed > 0) {
            log.info("Limpeza dos eventos: {} publicados, {} ids processados", outbox, processed);
        }
    }

    private int purge(String sql, Instant before) {
        return ((Number) em.createNativeQuery(sql)
                .setParameter("before", before).setParameter("max", batch).getSingleResult()).intValue();
    }
}

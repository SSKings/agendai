package com.sskings.agendai.tenant;

import com.sskings.agendai.db.ClusterLock;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;

/**
 * Apaga os estabelecimentos que passaram da carência do encerramento (3.5g2b, papel worker): em lotes pequenos (cada um
 * leva tudo do estabelecimento em cascata), uma instância por vez ({@link ClusterLock}), pela função
 * {@code tenants_purge_closed} (V23), que aposenta os links e deixa a linha "tenant.purged" na auditoria.
 */
@Slf4j
@Component
@ConditionalOnBooleanProperty(name = "agendai.jobs.enabled", matchIfMissing = true)
public class ClosedTenantsPurge {

    static final String LOCK = "estabelecimentos.encerrados";
    static final int BATCH = 5;
    static final int MAX_BATCHES = 20;

    @PersistenceContext
    private EntityManager em;

    private final TransactionTemplate tx;
    private final ClusterLock lock;
    private final Clock clock;

    public ClosedTenantsPurge(TransactionTemplate tx, ClusterLock lock, Clock clock) {
        this.tx = tx;
        this.lock = lock;
        this.clock = clock;
    }

    /** Quantos apagou; -1 se outra instância estava na vez. */
    @Scheduled(fixedDelayString = "${agendai.closing.every:PT1H}", initialDelayString = "${agendai.closing.every:PT1H}")
    public int run() {
        int total = 0;
        for (int i = 0; i < MAX_BATCHES; i++) {
            Integer n = tx.execute(s -> lock.tryLock(LOCK)
                    ? ((Number) em.createNativeQuery("SELECT tenants_purge_closed(CAST(:at AS timestamptz), :max)")
                        .setParameter("at", clock.instant().toString()).setParameter("max", BATCH)
                        .getSingleResult()).intValue()
                    : null);
            if (n == null) return i == 0 ? -1 : total;
            total += n;
            if (n < BATCH) break;
        }
        if (total > 0) log.info("Encerramento: {} estabelecimentos apagados depois da carência", total);
        return total;
    }
}

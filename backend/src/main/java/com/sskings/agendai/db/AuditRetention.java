package com.sskings.agendai.db;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;

/**
 * Retenção do log de auditoria (3.5f, papel worker): apaga o que passou de 180 dias, em lotes, uma instância por vez
 * ({@link ClusterLock}). O banco garante o piso: nada mais novo que 180 dias sai, seja qual for a data pedida.
 */
@Slf4j
@Component
@ConditionalOnBooleanProperty(name = "agendai.jobs.enabled", matchIfMissing = true)
public class AuditRetention {

    static final String LOCK = "auditoria.retencao";
    static final Duration KEEP = Duration.ofDays(180);
    static final int BATCH = 5000;
    static final int MAX_BATCHES = 20;

    @PersistenceContext
    private EntityManager em;

    private final TransactionTemplate tx;
    private final ClusterLock lock;
    private final Clock clock;

    public AuditRetention(TransactionTemplate tx, ClusterLock lock, Clock clock) {
        this.tx = tx;
        this.lock = lock;
        this.clock = clock;
    }

    /** Quantas linhas apagou; -1 se outra instância estava na vez. */
    @Scheduled(fixedDelayString = "${agendai.audit.every:PT6H}", initialDelayString = "${agendai.audit.every:PT6H}")
    public int run() {
        int total = 0;
        for (int i = 0; i < MAX_BATCHES; i++) {
            Integer n = tx.execute(s -> lock.tryLock(LOCK)
                    ? ((Number) em.createNativeQuery("SELECT audit_purge(CAST(:before AS timestamptz), :max)")
                        .setParameter("before", clock.instant().minus(KEEP).toString()).setParameter("max", BATCH)
                        .getSingleResult()).intValue()
                    : null);
            if (n == null) return i == 0 ? -1 : total;
            total += n;
            if (n < BATCH) break;
        }
        if (total > 0) log.info("Auditoria: {} linhas com mais de 180 dias apagadas", total);
        return total;
    }
}

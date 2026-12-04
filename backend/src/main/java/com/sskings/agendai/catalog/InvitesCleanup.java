package com.sskings.agendai.catalog;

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
 * Limpeza dos convites (3.5h1, papel worker): usados, revogados ou vencidos há 30 dias, pela função
 * {@code invites_purge} (V25, prazo no banco). Em lotes, uma instância por vez ({@link ClusterLock}).
 */
@Slf4j
@Component
@ConditionalOnBooleanProperty(name = "agendai.jobs.enabled", matchIfMissing = true)
public class InvitesCleanup {

    static final String LOCK = "convites.limpeza";
    static final int BATCH = 1000;
    static final int MAX_BATCHES = 20;

    @PersistenceContext
    private EntityManager em;

    private final TransactionTemplate tx;
    private final ClusterLock lock;
    private final Clock clock;

    public InvitesCleanup(TransactionTemplate tx, ClusterLock lock, Clock clock) {
        this.tx = tx;
        this.lock = lock;
        this.clock = clock;
    }

    /** Quantos apagou; -1 se outra instância estava na vez. */
    @Scheduled(fixedDelayString = "${agendai.invites.every:PT6H}", initialDelayString = "${agendai.invites.every:PT6H}")
    public int run() {
        int total = 0;
        int full = 0;
        for (int i = 0; i < MAX_BATCHES; i++) {
            Integer n = tx.execute(s -> lock.tryLock(LOCK)
                    ? ((Number) em.createNativeQuery("SELECT invites_purge(CAST(:at AS timestamptz), :max)")
                        .setParameter("at", clock.instant().toString()).setParameter("max", BATCH)
                        .getSingleResult()).intValue()
                    : null);
            if (n == null) return i == 0 ? -1 : total;
            total += n;
            if (n < BATCH) break;
            full++;
        }
        if (full == MAX_BATCHES) log.warn("Limpeza dos convites não acompanhou: {} lotes cheios", full);
        else if (total > 0) log.info("Limpeza dos convites: {} apagados", total);
        return total;
    }
}

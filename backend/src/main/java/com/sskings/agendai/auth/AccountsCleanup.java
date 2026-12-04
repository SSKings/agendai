package com.sskings.agendai.auth;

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
 * Limpeza da conta (3.5h1, papel worker): refresh tokens e sessões que já acabaram, links de conta vencidos, contas
 * nunca confirmadas e bloqueios de login antigos — pela função {@code accounts_cleanup} (V25), que guarda os
 * prazos. Em lotes, uma instância por vez ({@link ClusterLock}).
 */
@Slf4j
@Component
@ConditionalOnBooleanProperty(name = "agendai.jobs.enabled", matchIfMissing = true)
public class AccountsCleanup {

    static final String LOCK = "contas.limpeza";
    static final int BATCH = 1000;
    static final int MAX_BATCHES = 20;

    @PersistenceContext
    private EntityManager em;

    private final TransactionTemplate tx;
    private final ClusterLock lock;
    private final Clock clock;

    public AccountsCleanup(TransactionTemplate tx, ClusterLock lock, Clock clock) {
        this.tx = tx;
        this.lock = lock;
        this.clock = clock;
    }

    /** A soma, por lote, do tipo que mais teve linhas (a função devolve esse máximo); -1 se outra instância estava na vez. */
    @Scheduled(fixedDelayString = "${agendai.accounts.every:PT1H}", initialDelayString = "${agendai.accounts.every:PT1H}")
    public int run() {
        int total = 0;
        int full = 0;
        for (int i = 0; i < MAX_BATCHES; i++) {
            Integer n = tx.execute(s -> lock.tryLock(LOCK)
                    ? ((Number) em.createNativeQuery("SELECT accounts_cleanup(CAST(:at AS timestamptz), :max)")
                        .setParameter("at", clock.instant().toString()).setParameter("max", BATCH)
                        .getSingleResult()).intValue()
                    : null);
            if (n == null) return i == 0 ? -1 : total;
            total += n;
            if (n < BATCH) break;
            full++;
        }
        if (full == MAX_BATCHES) log.warn("Limpeza das contas não acompanhou: {} lotes cheios", full);
        else if (total > 0) log.info("Limpeza das contas: {} linhas (somando o maior tipo de cada lote)", total);
        return total;
    }
}

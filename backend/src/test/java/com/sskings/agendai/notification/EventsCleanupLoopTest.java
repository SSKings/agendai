package com.sskings.agendai.notification;

import com.sskings.agendai.db.ClusterLock;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** O laço de lotes da limpeza, sem banco: o caminho em que outra instância assume no meio. */
@ExtendWith(OutputCaptureExtension.class)
class EventsCleanupLoopTest {

    @Test
    @DisplayName("Perdeu a trava depois do primeiro lote (outra instância continua): para, conta o que fez, não avisa atraso")
    void lockLostMidway(CapturedOutput out) {
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(i -> ((TransactionCallback<?>) i.getArgument(0)).doInTransaction(null));
        ClusterLock lock = mock(ClusterLock.class);
        when(lock.tryLock(EventsCleanup.LOCK)).thenReturn(true, false);
        EntityManager em = mock(EntityManager.class);
        Query q = mock(Query.class, RETURNS_SELF);
        when(em.createNativeQuery(anyString())).thenReturn(q);
        when(q.getSingleResult()).thenReturn(2, 1);   // lote cheio de publicados, incompleto de processados
        EventsCleanup c = new EventsCleanup(tx, lock, Clock.systemUTC(), Duration.ofDays(7), Duration.ofDays(14), 2, 10);
        ReflectionTestUtils.setField(c, "em", em);
        assertThat(c.run()).isEqualTo(new EventsCleanup.Pass(true, 2, 1));
        assertThat(out.getOut()).contains("Limpeza dos eventos: 2 publicados, 1 ids processados").doesNotContain("não acompanhou");
    }

    @Test
    @DisplayName("Só os processados vêm cheios: continua até eles também virem incompletos, e o log conta só eles")
    void processedOnlyFull(CapturedOutput out) {
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(i -> ((TransactionCallback<?>) i.getArgument(0)).doInTransaction(null));
        ClusterLock lock = mock(ClusterLock.class);
        when(lock.tryLock(EventsCleanup.LOCK)).thenReturn(true);
        EntityManager em = mock(EntityManager.class);
        Query q = mock(Query.class, RETURNS_SELF);
        when(em.createNativeQuery(anyString())).thenReturn(q);
        when(q.getSingleResult()).thenReturn(0, 2, 0, 1);   // 1º lote: 0 publicados, processados cheio; 2º: 0 e 1
        EventsCleanup c = new EventsCleanup(tx, lock, Clock.systemUTC(), Duration.ofDays(7), Duration.ofDays(14), 2, 10);
        ReflectionTestUtils.setField(c, "em", em);
        assertThat(c.run()).isEqualTo(new EventsCleanup.Pass(true, 0, 3));
        assertThat(out.getOut()).contains("Limpeza dos eventos: 0 publicados, 3 ids processados").doesNotContain("não acompanhou");
    }

    /** Limpeza com lote 2, trava sempre livre e as contagens dadas, na ordem (publicados, processados, publicados…). */
    static EventsCleanup with(int maxBatches, Integer... counts) {
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(i -> ((TransactionCallback<?>) i.getArgument(0)).doInTransaction(null));
        ClusterLock lock = mock(ClusterLock.class);
        when(lock.tryLock(EventsCleanup.LOCK)).thenReturn(true);
        EntityManager em = mock(EntityManager.class);
        Query q = mock(Query.class, RETURNS_SELF);
        when(em.createNativeQuery(anyString())).thenReturn(q);
        when(q.getSingleResult()).thenReturn(counts[0], java.util.Arrays.copyOfRange(counts, 1, counts.length));
        EventsCleanup c = new EventsCleanup(tx, lock, Clock.systemUTC(), Duration.ofDays(7), Duration.ofDays(14), 2, maxBatches);
        ReflectionTestUtils.setField(c, "em", em);
        return c;
    }

    @Test
    @DisplayName("Só os publicados vêm cheios (lote exato): continua; o log conta só eles")
    void outboxOnlyFull(CapturedOutput out) {
        assertThat(with(10, 2, 0, 1, 0).run()).isEqualTo(new EventsCleanup.Pass(true, 3, 0));
        assertThat(out.getOut()).contains("Limpeza dos eventos: 3 publicados, 0 ids processados");
    }

    @Test
    @DisplayName("Nada a apagar: nenhuma linha no log")
    void nothingNoLog(CapturedOutput out) {
        assertThat(with(10, 0, 0).run()).isEqualTo(new EventsCleanup.Pass(true, 0, 0));
        assertThat(out.getOut()).doesNotContain("Limpeza dos eventos");
    }

    @Test
    @DisplayName("Todos os lotes cheios até o teto: conta o que apagou e avisa que não acompanhou")
    void capReached(CapturedOutput out) {
        assertThat(with(2, 2, 2, 2, 2).run()).isEqualTo(new EventsCleanup.Pass(true, 4, 4));
        assertThat(out.getOut()).contains("Limpeza dos eventos: 4 publicados, 4 ids processados")
                .contains("Limpeza dos eventos não acompanhou: 2 lotes cheios");
    }
}

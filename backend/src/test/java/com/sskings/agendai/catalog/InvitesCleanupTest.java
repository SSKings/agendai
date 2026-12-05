package com.sskings.agendai.catalog;

import com.sskings.agendai.db.ClusterLock;

import com.sskings.agendai.support.MutableClock;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Os ramos da limpeza dos convites (3.5h1), um a um (a integração prova a função do banco). */
class InvitesCleanupTest {

    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final ClusterLock lock = mock(ClusterLock.class);
    private final EntityManager em = mock(EntityManager.class);
    private final Query query = mock(Query.class);
    private final InvitesCleanup retention = new InvitesCleanup(tx, lock, new MutableClock());

    InvitesCleanupTest() {
        ReflectionTestUtils.setField(retention, "em", em);
        when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null));
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
    }

    @Test
    @DisplayName("Outra instância na vez: -1, nada apagado")
    void otherInstance() {
        when(lock.tryLock(InvitesCleanup.LOCK)).thenReturn(false);
        assertThat(retention.run()).isEqualTo(-1);
    }

    @Test
    @DisplayName("Lotes cheios continuam; lote incompleto para; trava perdida no meio devolve o que já apagou")
    void batches() {
        when(lock.tryLock(InvitesCleanup.LOCK)).thenReturn(true);
        when(query.getSingleResult()).thenReturn(InvitesCleanup.BATCH, InvitesCleanup.BATCH - 1);
        assertThat(retention.run()).isEqualTo(2 * InvitesCleanup.BATCH - 1);

        when(lock.tryLock(InvitesCleanup.LOCK)).thenReturn(true, false);
        when(query.getSingleResult()).thenReturn(InvitesCleanup.BATCH);
        assertThat(retention.run()).isEqualTo(InvitesCleanup.BATCH);
    }

    @Test
    @DisplayName("No máximo MAX_BATCHES lotes por passada; nada para apagar devolve 0")
    void capAndEmpty() {
        when(lock.tryLock(InvitesCleanup.LOCK)).thenReturn(true);
        when(query.getSingleResult()).thenReturn(InvitesCleanup.BATCH);
        assertThat(retention.run()).isEqualTo(InvitesCleanup.BATCH * InvitesCleanup.MAX_BATCHES);
        verify(query, times(InvitesCleanup.MAX_BATCHES)).getSingleResult();
        when(query.getSingleResult()).thenReturn(0);
        assertThat(retention.run()).isZero();
    }
}

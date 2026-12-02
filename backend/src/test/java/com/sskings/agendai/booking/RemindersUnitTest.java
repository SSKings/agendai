package com.sskings.agendai.booking;

import com.sskings.agendai.notification.Outbox;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** O texto e o laço de lotes dos lembretes, sem banco. */
@ExtendWith(OutputCaptureExtension.class)
class RemindersUnitTest {

    static final Instant START = Instant.parse("2027-03-01T12:00:00Z");   // 09:00 em São Paulo

    static Reminders.Due due(String kind) {
        return new Reminders.Due(UUID.randomUUID(), kind, "carla@exemplo.com", "Carla", START, "America/Sao_Paulo",
                "Barbearia Centro", "Corte", "João", "barbearia-centro");
    }

    @Test
    @DisplayName("Texto: no fuso do estabelecimento, assunto e abertura conforme o tipo, sem link (o pessoal veio na confirmação)")
    void text() {
        assertThat(Reminders.when(due("24h"))).isEqualTo("segunda-feira, 01/03 às 09:00");
        assertThat(Reminders.subject(due("24h"))).isEqualTo("Lembrete do seu agendamento — Barbearia Centro");
        assertThat(Reminders.subject(due("2h"))).isEqualTo("Seu atendimento é daqui a pouco — Barbearia Centro");
        String link = "https://agendai.app/agendar/barbearia-centro/lembretes#tok";
        assertThat(Reminders.text(due("24h"), Reminders.when(due("24h")), link)).startsWith("Olá, Carla! Lembrete do seu agendamento em "
                + "Barbearia Centro: Corte com João, segunda-feira, 01/03 às 09:00.").contains("link pessoal")
                .endsWith("Não quer mais lembretes de Barbearia Centro? " + link + "\n");
        assertThat(Reminders.text(due("2h"), "x", link)).startsWith("Olá, Carla! Seu atendimento é daqui a pouco em Barbearia Centro");
        assertThat(Reminders.instant(START.atOffset(ZoneOffset.ofHours(-3)))).isEqualTo(START);
        assertThat(Reminders.instant(START)).isEqualTo(START);
        Reminders.Due lisbon = new Reminders.Due(UUID.randomUUID(), "24h", "x@exemplo.com", "Ana", START, "Europe/Lisbon",
                "Loja", "Corte", "João", "loja");
        assertThat(Reminders.when(lisbon)).as("o fuso vem do estabelecimento").isEqualTo("segunda-feira, 01/03 às 12:00");
    }

    record Fixture(Reminders reminders, Query claim, Query purge, Outbox outbox, com.sskings.agendai.db.ClusterLock lock) {}

    static Fixture fixture(int batch, int maxBatches) {
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(i -> ((TransactionCallback<?>) i.getArgument(0)).doInTransaction(null));
        doAnswer(i -> {
            ((java.util.function.Consumer<org.springframework.transaction.TransactionStatus>) i.getArgument(0)).accept(null);
            return null;
        }).when(tx).executeWithoutResult(any());
        EntityManager em = mock(EntityManager.class);
        Query claim = mock(Query.class, RETURNS_SELF);
        Query purge = mock(Query.class, RETURNS_SELF);
        Query link = mock(Query.class, RETURNS_SELF);
        when(link.getSingleResult()).thenReturn("tok");
        when(em.createNativeQuery(anyString())).thenAnswer(i -> {
            String sql = i.getArgument(0);
            return sql.contains("reminders_claim") ? claim : sql.contains("reminder_link") ? link : purge;
        });
        Outbox outbox = mock(Outbox.class);
        com.sskings.agendai.db.ClusterLock lock = mock(com.sskings.agendai.db.ClusterLock.class);
        when(lock.tryLock(Reminders.PURGE_LOCK)).thenReturn(true);
        Reminders r = new Reminders(tx, outbox, lock, Clock.fixed(START, ZoneOffset.UTC), batch, maxBatches, "https://agendai.app");
        ReflectionTestUtils.setField(r, "em", em);
        return new Fixture(r, claim, purge, outbox, lock);
    }

    static Object[] row(String email, String zone) {
        return new Object[]{UUID.randomUUID(), "24h", email, "Ana", START, zone, "Loja", "Corte", "João", "loja"};
    }

    @Test
    @DisplayName("Lotes: repete enquanto vem cheio, até o teto; cada lembrete com e-mail vai para o outbox; no fim, a limpeza")
    void batches(CapturedOutput out) {
        Fixture f = fixture(2, 2);
        List<Object[]> full = new ArrayList<>(List.of(row("a@x.com", "America/Sao_Paulo"), row("a@x.com", "America/Sao_Paulo")));
        when(f.claim().getResultList()).thenReturn(full, full, full);
        assertThat(f.reminders().run()).as("2 lotes cheios: para no teto").isEqualTo(4);
        verify(f.outbox(), times(4)).reminderFromJob(any(), argThat("a@x.com"::equals), argThat(s -> s.startsWith("Lembrete")),
                argThat(t -> t.contains("https://agendai.app/agendar/loja/lembretes#tok")),
                argThat("https://agendai.app/agendar/loja/lembretes#tok"::equals));
        verify(f.purge()).getSingleResult();
        assertThat(out.getOut()).contains("Lembretes enviados para o outbox: 4");
    }

    @Test
    @DisplayName("Sem e-mail conta no lote (não para a passada cedo) mas não gera aviso; fuso ruim pula só aquele, com log")
    void skipsWithoutStopping(CapturedOutput out) {
        Fixture f = fixture(2, 5);
        List<Object[]> first = new ArrayList<>(List.of(row(null, "America/Sao_Paulo"), row("b@x.com", "Fuso/Inexistente")));
        List<Object[]> second = new ArrayList<>(); second.add(row("c@x.com", "America/Sao_Paulo"));
        when(f.claim().getResultList()).thenReturn(first, second);
        assertThat(f.reminders().run()).as("lote 1 cheio (2, com o sem e-mail): segue; lote 2 incompleto: para").isEqualTo(1);
        verify(f.outbox(), times(1)).reminderFromJob(any(), argThat("c@x.com"::equals), anyString(), anyString(), anyString());
        org.mockito.Mockito.verifyNoMoreInteractions(f.outbox());
        assertThat(out.getOut()).contains("sem texto (ZoneRulesException)").doesNotContain("b@x.com");
    }

    @Test
    @DisplayName("Nada vencido: sem aviso, sem log; outra réplica limpando: esta não limpa")
    void nothingDue(CapturedOutput out) {
        Fixture f = fixture(2, 5);
        when(f.claim().getResultList()).thenReturn(List.of());
        when(f.lock().tryLock(Reminders.PURGE_LOCK)).thenReturn(false);
        assertThat(f.reminders().run()).isZero();
        verify(f.purge(), times(0)).getSingleResult();
        assertThat(out.getOut()).doesNotContain("Lembretes enviados");
    }
}

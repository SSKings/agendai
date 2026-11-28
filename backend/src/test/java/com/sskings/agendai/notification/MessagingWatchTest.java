package com.sskings.agendai.notification;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** As decisões do vigia: números, quando alerta, quando resolve, e só na mudança de estado. */
@ExtendWith(OutputCaptureExtension.class)
class MessagingWatchTest {

    final Instant now = Instant.parse("2026-11-30T12:00:00Z");
    final TransactionTemplate tx = mock(TransactionTemplate.class);
    final EntityManager em = mock(EntityManager.class);
    final Query backlog = mock(Query.class);
    final AmqpAdmin admin = mock(AmqpAdmin.class);
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    final Map<String, Long> depth = new HashMap<>();
    final MessagingWatch watch = new MessagingWatch(tx, admin, registry, Clock.fixed(now, ZoneOffset.UTC), Duration.ofMinutes(5));

    MessagingWatchTest() {
        ReflectionTestUtils.setField(watch, "em", em);
        when(tx.execute(any())).thenAnswer(i -> ((TransactionCallback<?>) i.getArgument(0)).doInTransaction(null));
        when(em.createNativeQuery(anyString())).thenReturn(backlog);
        for (String q : MessagingWatch.QUEUES) depth.put(q, 0L);
        when(admin.getQueueInfo(anyString())).thenAnswer(i -> {
            Long n = depth.get((String) i.getArgument(0));
            if (n == null) return null;
            if (n == -2) throw new org.springframework.amqp.AmqpConnectException(new java.net.ConnectException("fora"));
            return new QueueInformation(i.getArgument(0), n.intValue(), 1);
        });
        outbox(0, null);
    }

    void outbox(long pending, Object oldest) {
        when(backlog.getSingleResult()).thenReturn(new Object[]{pending, oldest});
    }

    double gauge(String name, String queue) {
        var search = registry.find(name);
        if (queue != null) search = search.tag("queue", queue);
        return search.gauge().value();
    }

    @Test
    @DisplayName("Tudo em dia: sem alerta; as métricas mostram zero (antes da primeira passada, -1 = não medido)")
    void healthy() {
        assertThat(gauge("agendai.outbox.pending", null)).isEqualTo(-1);
        MessagingWatch.Status s = watch.run();
        assertThat(s.alerts()).isEmpty();
        assertThat(s.pending()).isZero();
        assertThat(s.oldestAge()).isZero();
        assertThat(gauge("agendai.outbox.pending", null)).isZero();
        assertThat(gauge("agendai.outbox.oldest.age", null)).isZero();
        for (String q : MessagingWatch.QUEUES) assertThat(gauge("agendai.queue.messages", q)).as(q).isZero();
    }

    @Test
    @DisplayName("Outbox parado: alerta quando o mais antigo passa de 5 min (5 min exatos ainda não); avisa uma vez e avisa ao resolver")
    void outboxStuck(CapturedOutput out) {
        outbox(3, now.minus(Duration.ofMinutes(5)));
        assertThat(watch.run().alerts()).as("no limite").isEmpty();
        outbox(4, now.minus(Duration.ofMinutes(5)).minusSeconds(1));
        MessagingWatch.Status s = watch.run();
        assertThat(s.alerts()).containsExactly("outbox");
        assertThat(s.oldestAge()).isEqualTo(Duration.ofSeconds(301));
        assertThat(gauge("agendai.outbox.pending", null)).isEqualTo(4);
        assertThat(gauge("agendai.outbox.oldest.age", null)).isEqualTo(301);
        watch.run();
        assertThat(out.getOut().split("ALERTA outbox", -1)).as("só na mudança").hasSize(2);
        assertThat(out.getOut()).contains("publicador parado ou RabbitMQ fora").contains("pendentes no outbox: 4");
        outbox(0, null);
        assertThat(watch.run().alerts()).isEmpty();
        assertThat(out.getOut()).contains("Alerta resolvido: outbox");
    }

    @Test
    @DisplayName("A data do banco pode vir como OffsetDateTime: mesma conta")
    void offsetDateTime() {
        outbox(1, now.minus(Duration.ofMinutes(10)).atOffset(ZoneOffset.ofHours(-3)));
        assertThat(watch.run().oldestAge()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    @DisplayName("Fila de falhas e não roteados com mensagens: um alerta cada; os números vão para as métricas")
    void queues(CapturedOutput out) {
        depth.put(Messaging.EMAIL_DLQ, 2L);
        depth.put(Messaging.UNROUTED, 1L);
        depth.put(Messaging.EMAIL_QUEUE, 7L);
        MessagingWatch.Status s = watch.run();
        assertThat(s.alerts()).containsExactly("dlq", "unrouted");
        assertThat(s.queues()).containsEntry(Messaging.EMAIL_QUEUE, 7L).containsEntry(Messaging.EMAIL_DLQ, 2L);
        assertThat(gauge("agendai.queue.messages", Messaging.EMAIL_DLQ)).isEqualTo(2);
        assertThat(out.getOut()).contains("ALERTA dlq").contains("ALERTA unrouted").contains("docs/operacao.md");
        depth.put(Messaging.EMAIL_DLQ, 0L);
        assertThat(watch.run().alerts()).containsExactly("unrouted");
        assertThat(out.getOut()).contains("Alerta resolvido: dlq").doesNotContain("Alerta resolvido: unrouted");
    }

    @Test
    @DisplayName("Fila sumida: -1 e alerta de medição, mas as outras filas continuam sendo medidas")
    void missingQueue(CapturedOutput out) {
        depth.put(Messaging.EMAIL_WAIT, 5L);
        assertThat(watch.run().alerts()).as("espera com mensagens é o normal com o provedor fora").isEmpty();
        depth.remove(Messaging.EMAIL_WAIT);
        depth.put(Messaging.EMAIL_DLQ, 1L);
        MessagingWatch.Status s = watch.run();
        assertThat(s.alerts()).containsExactly("broker", "dlq");
        assertThat(s.queues()).containsEntry(Messaging.EMAIL_WAIT, -1L).containsEntry(Messaging.EMAIL_DLQ, 1L);
        assertThat(out.getOut()).contains("não foi possível medir as filas");
    }

    @Test
    @DisplayName("Broker fora: para na primeira fila (não espera o tempo limite de cada uma), tudo -1 e um alerta")
    void brokerDown() {
        depth.put(Messaging.EMAIL_QUEUE, -2L);
        MessagingWatch.Status s = watch.run();
        assertThat(s.alerts()).containsExactly("broker");
        assertThat(s.queues().values()).containsOnly(-1L);
        assertThat(gauge("agendai.queue.messages", Messaging.EMAIL_DLQ)).isEqualTo(-1);
        verify(admin, times(1)).getQueueInfo(anyString());
    }

    @Test
    @DisplayName("Banco fora: outbox -1 e alerta próprio, e as filas ainda são medidas")
    void databaseDown(CapturedOutput out) {
        watch.run();
        when(backlog.getSingleResult()).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("banco fora"));
        MessagingWatch.Status s = watch.run();
        assertThat(s.alerts()).containsExactly("db");
        assertThat(s.pending()).isEqualTo(-1);
        assertThat(gauge("agendai.outbox.pending", null)).isEqualTo(-1);
        assertThat(gauge("agendai.outbox.oldest.age", null)).isEqualTo(-1);
        assertThat(s.queues().values()).containsOnly(0L);
        assertThat(out.getOut()).contains("não foi possível medir o outbox no banco");
    }

    @Test
    @DisplayName("Relógio do banco adiantado (mais antigo 'no futuro'): idade 0 na métrica, sem alerta")
    void clockSkew() {
        outbox(1, now.plus(Duration.ofMinutes(1)));
        assertThat(watch.run().alerts()).isEmpty();
        assertThat(gauge("agendai.outbox.oldest.age", null)).isZero();
    }

    @Test
    @DisplayName("Linha de alerta e de resolução levam o campo agendai.alert (é por ele que o coletor de log notifica)")
    void alertKeyValue() {
        Logger logger = (Logger) LoggerFactory.getLogger(MessagingWatch.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            depth.put(Messaging.UNROUTED, 1L);
            watch.run();
            depth.put(Messaging.UNROUTED, 0L);
            watch.run();
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).hasSize(2);
        for (ILoggingEvent e : appender.list) {
            assertThat(e.getKeyValuePairs()).singleElement().satisfies(kv -> {
                assertThat(kv.key).isEqualTo("agendai.alert");
                assertThat(kv.value).isEqualTo("unrouted");
            });
        }
        assertThat(appender.list.get(0).getLevel()).isEqualTo(Level.WARN);
        assertThat(appender.list.get(1).getLevel()).isEqualTo(Level.INFO);
    }

    @Test
    @DisplayName("Cada alerta tem a sua explicação; a idade sai em segundos")
    void descriptions() {
        assertThat(MessagingWatch.describe("outbox")).isEqualTo("eventos parados no outbox (publicador parado ou RabbitMQ fora)");
        assertThat(MessagingWatch.describe("dlq")).isEqualTo("mensagens na fila de falhas (veja o motivo no log do worker e reenvie: docs/operacao.md)");
        assertThat(MessagingWatch.describe("unrouted")).isEqualTo("eventos sem fila em agendai.unrouted (tipo sem consumidor ou binding faltando)");
        assertThat(MessagingWatch.describe("db")).isEqualTo("não foi possível medir o outbox no banco");
        assertThat(MessagingWatch.describe("broker")).isEqualTo("não foi possível medir as filas do RabbitMQ");
        assertThat(registry.find("agendai.outbox.oldest.age").gauge().getId().getBaseUnit()).isEqualTo("seconds");
    }
}

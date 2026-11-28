package com.sskings.agendai.notification;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.GetResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.amqp.rabbit.core.ChannelCallback;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.ExitCodeGenerator;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.support.GenericApplicationContext;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** O reenvio com um canal falso: a ordem que garante não perder mensagem, os cabeçalhos e os descartes. */
@ExtendWith(OutputCaptureExtension.class)
class DeadLetterRedriveUnitTest {

    final Instant now = Instant.parse("2026-11-30T12:00:00Z");
    final Channel ch = mock(Channel.class);
    final RabbitTemplate rabbit = mock(RabbitTemplate.class);
    final DeadLetterRedrive redrive = new DeadLetterRedrive(rabbit, null, Clock.fixed(now, ZoneOffset.UTC), 10, code -> { });

    DeadLetterRedriveUnitTest() throws Exception {
        when(rabbit.execute(any())).thenAnswer(i -> ((ChannelCallback<?>) i.getArgument(0)).doInRabbit(ch));
    }

    static GetResponse got(long tag, Map<String, Object> headers, Date published) {
        AMQP.BasicProperties p = new AMQP.BasicProperties.Builder().messageId("m" + tag).contentType("application/json")
                .headers(headers).timestamp(published).build();
        return new GetResponse(new Envelope(tag, false, "", Messaging.EMAIL_DLQ), p, "{}".getBytes(StandardCharsets.UTF_8), 0);
    }

    @Test
    @DisplayName("Publica, espera a confirmação e só então retira; tentativas zeradas, o resto dos cabeçalhos e o id iguais")
    void orderAndHeaders() throws Exception {
        when(ch.messageCount(Messaging.EMAIL_DLQ)).thenReturn(1L);
        when(ch.basicGet(Messaging.EMAIL_DLQ, false)).thenReturn(got(7, Map.of(EmailWorker.ATTEMPT, 180, "x-outro", "fica"), null));
        assertThat(redrive.redrive(10)).isEqualTo(new DeadLetterRedrive.Redriven(1, 0));
        ArgumentCaptor<AMQP.BasicProperties> props = ArgumentCaptor.forClass(AMQP.BasicProperties.class);
        InOrder order = inOrder(ch);
        order.verify(ch).basicPublish(eq(""), eq(Messaging.EMAIL_QUEUE), props.capture(), any(byte[].class));
        order.verify(ch).waitForConfirmsOrDie(DeadLetterRedrive.CONFIRM_TIMEOUT_MS);
        order.verify(ch).basicAck(7, false);
        assertThat(props.getValue().getHeaders()).doesNotContainKey(EmailWorker.ATTEMPT)
                .containsEntry("x-outro", "fica").containsEntry(DeadLetterRedrive.REDRIVEN, 1);
        assertThat(props.getValue().getMessageId()).isEqualTo("m7");
        assertThat(props.getValue().getContentType()).isEqualTo("application/json");
    }

    @Test
    @DisplayName("Broker não confirmou: não retira da fila de falhas, e o erro chega a quem chamou")
    void noConfirmNoAck() throws Exception {
        when(ch.messageCount(Messaging.EMAIL_DLQ)).thenReturn(1L);
        when(ch.basicGet(Messaging.EMAIL_DLQ, false)).thenReturn(got(3, null, null));
        doThrow(new TimeoutException("sem confirmação")).when(ch).waitForConfirmsOrDie(anyLong());
        assertThatThrownBy(() -> redrive.redrive(10)).isInstanceOf(TimeoutException.class);
        verify(ch, never()).basicAck(anyLong(), anyBoolean());
    }

    @Test
    @DisplayName("Sem cabeçalhos: sai com um reenvio; a fila esvaziou antes da contagem: para sem erro")
    void noHeadersAndShorterQueue() throws Exception {
        when(ch.messageCount(Messaging.EMAIL_DLQ)).thenReturn(5L);
        when(ch.basicGet(Messaging.EMAIL_DLQ, false)).thenReturn(got(1, null, null), (GetResponse) null);
        assertThat(redrive.redrive(10)).isEqualTo(new DeadLetterRedrive.Redriven(1, 0));
        ArgumentCaptor<AMQP.BasicProperties> props = ArgumentCaptor.forClass(AMQP.BasicProperties.class);
        verify(ch).basicPublish(eq(""), eq(Messaging.EMAIL_QUEUE), props.capture(), any(byte[].class));
        assertThat(props.getValue().getHeaders()).containsExactly(Map.entry(DeadLetterRedrive.REDRIVEN, 1));
    }

    @Test
    @DisplayName("Descarta sem reenviar: publicada há mais de 7 dias, ou já reenviada 3 vezes; 7 dias exatos e 2 reenvios ainda vão")
    void discards() throws Exception {
        Date old = Date.from(now.minus(Duration.ofDays(7)).minusSeconds(1));
        Date limit = Date.from(now.minus(Duration.ofDays(7)));
        when(ch.messageCount(Messaging.EMAIL_DLQ)).thenReturn(4L);
        when(ch.basicGet(Messaging.EMAIL_DLQ, false)).thenReturn(
                got(1, null, old),
                got(2, Map.of(DeadLetterRedrive.REDRIVEN, 3), null),
                got(3, null, limit),
                got(4, Map.of(DeadLetterRedrive.REDRIVEN, 2), null));
        assertThat(redrive.redrive(10)).isEqualTo(new DeadLetterRedrive.Redriven(2, 2));
        verify(ch).basicAck(1, false);
        verify(ch).basicAck(2, false);
        List<AMQP.BasicProperties> sent = new ArrayList<>();
        ArgumentCaptor<AMQP.BasicProperties> props = ArgumentCaptor.forClass(AMQP.BasicProperties.class);
        verify(ch, org.mockito.Mockito.times(2)).basicPublish(eq(""), eq(Messaging.EMAIL_QUEUE), props.capture(), any(byte[].class));
        sent.addAll(props.getAllValues());
        assertThat(sent).extracting(AMQP.BasicProperties::getMessageId).containsExactly("m3", "m4");
        assertThat(sent.get(1).getHeaders()).containsEntry(DeadLetterRedrive.REDRIVEN, 3);
    }

    @Test
    @DisplayName("Limite menor que a fila: pega só o limite")
    void limit() throws Exception {
        when(ch.messageCount(Messaging.EMAIL_DLQ)).thenReturn(10L);
        when(ch.basicGet(Messaging.EMAIL_DLQ, false)).thenReturn(got(1, null, null), got(2, null, null), got(3, null, null));
        assertThat(redrive.redrive(2)).isEqualTo(new DeadLetterRedrive.Redriven(2, 0));
        verify(ch, org.mockito.Mockito.times(2)).basicGet(Messaging.EMAIL_DLQ, false);
    }

    @Test
    @DisplayName("Como comando: reenvia, conta no log (o CI confere esta linha), fecha o contexto e sai com o código do Spring")
    void runExits(CapturedOutput out) {
        RabbitTemplate fake = mock(RabbitTemplate.class);
        doReturn(new DeadLetterRedrive.Redriven(3, 1)).when(fake).execute(any());
        GenericApplicationContext ctx = new GenericApplicationContext();
        ctx.registerBean(ExitCodeGenerator.class, () -> () -> 7);
        ctx.refresh();
        List<Integer> codes = new ArrayList<>();
        new DeadLetterRedrive(fake, ctx, Clock.systemUTC(), 5, codes::add).run(null);
        assertThat(codes).containsExactly(7);
        assertThat(ctx.isActive()).isFalse();
        assertThat(out.getOut()).contains("Reenvio da fila de falhas: 3 e-mail(s) devolvido(s)").contains("1 descartado(s)");
        // o construtor do Spring (System.exit de verdade): só para a cobertura, nunca rodado aqui
        assertThat(new DeadLetterRedrive(fake, ctx, Clock.systemUTC(), 5)).isNotNull();
        assertThat(DeadLetterRedrive.redriven(null)).isZero();
        assertThat(DeadLetterRedrive.redriven("dois")).isZero();
        assertThat(DeadLetterRedrive.redriven(4L)).isEqualTo(4);
    }
}

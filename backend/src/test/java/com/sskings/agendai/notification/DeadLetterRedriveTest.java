package com.sskings.agendai.notification;

import com.sskings.agendai.support.IntegrationTest;
import com.sskings.agendai.support.MailBox;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Reenvio da fila de falhas e vigia contra o broker e o banco de verdade (o worker do contexto de teste consome o que
 * volta). O broker é compartilhado com as outras classes: cada teste começa com as filas de e-mail paradas e vazias e
 * só olha as próprias mensagens.
 */
class DeadLetterRedriveTest extends IntegrationTest {

    @Autowired RabbitTemplate rabbit;
    @Autowired MailBox mail;
    @Autowired ConfigurableApplicationContext context;
    @Autowired MessagingWatch watch;
    @PersistenceContext EntityManager em;

    long depth(String queue) {
        return rabbit.execute(ch -> ch.messageCount(queue));
    }

    /** Espera o que outros testes deixaram na espera e na fila dos e-mails assentar, e esvazia a fila de falhas. */
    void quiet() {
        for (int i = 0; i < 100 && depth(Messaging.EMAIL_QUEUE) + depth(Messaging.EMAIL_WAIT) > 0; i++) sleep();
        while (rabbit.receive(Messaging.EMAIL_DLQ, 200) != null) { /* começa vazia */ }
    }

    void park(String id, String subject) {
        String body = "{\"to\":\"" + to + "\",\"subject\":\"" + subject + "\",\"text\":\"Olá\"}";
        var b = MessageBuilder.withBody(body.getBytes(StandardCharsets.UTF_8)).setContentType("application/json")
                .setHeader(EmailWorker.ATTEMPT, 180);
        if (id != null) b.setMessageId(id);
        send(b.build());
    }

    final String to = email();

    /** Com a confirmação do broker, e espera a fila mostrar a mensagem (a contagem é o limite de uma passada). */
    void send(Message m) {
        long before = depth(Messaging.EMAIL_DLQ);
        rabbit.invoke(ops -> {
            ops.send("", Messaging.EMAIL_DLQ, m);
            ops.waitForConfirmsOrDie(5000);
            return null;
        });
        for (int i = 0; i < 50 && depth(Messaging.EMAIL_DLQ) <= before; i++) sleep();
    }

    /** As mensagens deste teste que estão na fila de falhas (as outras voltam para lá). */
    List<Message> mine() {
        List<Message> found = new ArrayList<>();
        List<Message> others = new ArrayList<>();
        Message m;
        while ((m = rabbit.receive(Messaging.EMAIL_DLQ, 500)) != null) {
            (new String(m.getBody(), StandardCharsets.UTF_8).contains(to) ? found : others).add(m);
        }
        others.forEach(this::send);
        return found;
    }

    static void sleep() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    DeadLetterRedrive redrive() {
        return new DeadLetterRedrive(rabbit, context, clock, 10, code -> { });
    }

    @Test
    @DisplayName("Devolve até o limite, na ordem; o e-mail sai (tentativas zeradas); o resto fica na fila de falhas")
    void redrivesUpToLimit() throws Exception {
        quiet();
        park(UUID.randomUUID().toString(), "Reenvio 1");
        park(UUID.randomUUID().toString(), "Reenvio 2");
        park(UUID.randomUUID().toString(), "Reenvio 3");
        assertThat(redrive().redrive(2)).isEqualTo(new DeadLetterRedrive.Redriven(2, 0));
        assertThat(mail.awaitTextTo(to, "Reenvio 1")).isNotNull();
        assertThat(mail.awaitTextTo(to, "Reenvio 2")).isNotNull();
        List<Message> left = mine();
        assertThat(left).singleElement().satisfies(m ->
                assertThat(new String(m.getBody(), StandardCharsets.UTF_8)).contains("Reenvio 3"));
        assertThat(mail.countTo(to, "Reenvio 3")).isZero();
    }

    /** Espera uma mensagem deste teste voltar à fila de falhas e a tira de lá. */
    Message awaitMine() {
        for (int i = 0; i < 50; i++) {
            List<Message> m = mine();
            if (!m.isEmpty()) return m.get(0);
            sleep();
        }
        return null;
    }

    @Test
    @DisplayName("Malformada volta marcada (1, 2, 3 reenvios), a passada não a pega de novo, e na terceira volta é descartada")
    void malformedUntilDiscarded() {
        quiet();
        park(null, "Sem id");
        for (int round = 1; round <= DeadLetterRedrive.MAX_REDRIVES; round++) {
            assertThat(redrive().redrive(10)).as("rodada " + round + ": só o que estava lá no começo")
                    .isEqualTo(new DeadLetterRedrive.Redriven(1, 0));
            Message back = awaitMine();   // o worker a devolve para a fila de falhas
            assertThat(back).as("rodada " + round).isNotNull();
            assertThat(back.getMessageProperties().<Integer>getHeader(DeadLetterRedrive.REDRIVEN)).isEqualTo(round);
            send(back);
        }
        assertThat(redrive().redrive(10)).isEqualTo(new DeadLetterRedrive.Redriven(0, 1));
        assertThat(mine()).as("descartada: não volta").isEmpty();
    }

    @Test
    @DisplayName("Vigia contra o banco e o broker de verdade: mede o outbox e as filas, alerta a fila de falhas e resolve")
    void watchSeesDeadLetters() {
        quiet();
        MessagingWatch.Status before = watch.run();
        assertThat(before.pending()).isNotNegative();
        assertThat(before.queues()).containsKeys(MessagingWatch.QUEUES.toArray(String[]::new)).doesNotContainValue(-1L);
        park(UUID.randomUUID().toString(), "Parada");
        MessagingWatch.Status parked = watch.run();
        assertThat(parked.queues().get(Messaging.EMAIL_DLQ)).isGreaterThanOrEqualTo(1L);
        assertThat(parked.alerts()).contains("dlq");
        quiet();
        assertThat(watch.run().alerts()).doesNotContain("dlq");
    }

    @Test
    @DisplayName("O timestamptz que o Hibernate devolve numa consulta nativa vira instante (a idade do outbox)")
    void instantFromDatabase() {
        Object now = em.createNativeQuery("SELECT cast(now() as timestamptz)").getSingleResult();
        assertThat(MessagingWatch.instant(now)).isCloseTo(java.time.Instant.now(), org.assertj.core.api.Assertions.within(1,
                java.time.temporal.ChronoUnit.MINUTES));
    }
}

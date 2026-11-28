package com.sskings.agendai.notification;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.GetResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.function.IntConsumer;

/**
 * Reenvio da fila de falhas (papel "redrive": comando avulso, docs/operacao.md). Corrigida a causa (provedor de e-mail
 * de volta, configuração), devolve até {@code agendai.redrive.max} e-mails da fila de falhas para a fila deles, com as
 * tentativas zeradas, e sai. Um por vez e sem perder nenhum: só confirma a retirada (ack) depois que o broker confirmou
 * a nova publicação — caindo no meio, a mensagem continua na fila de falhas. Pega no máximo as que estavam lá no
 * começo: as que falharem de novo voltam para o fim da fila e não são pegas de novo nesta passada. O worker é
 * idempotente: um e-mail que já tinha saído não sai duas vezes.
 * <p>
 * Descarta (retira sem reenviar) o que não deve circular mais: publicado há mais de 7 dias (o prazo da fila de falhas,
 * contado da publicação — reenviar zeraria o prazo e o e-mail e o link pessoal ficariam no broker para sempre; e um
 * aviso tão velho já não vale) ou reenviado {@link #MAX_REDRIVES} vezes (sem conserto, como a malformada).
 */
@Slf4j
@Component
@Profile("redrive")
class DeadLetterRedrive implements ApplicationRunner {

    static final String REDRIVEN = "x-agendai-redriven";
    static final long CONFIRM_TIMEOUT_MS = 5000;
    static final int MAX_REDRIVES = 3;
    static final Duration MAX_AGE = Duration.ofMillis(Messaging.PARKED_TTL_MS);

    /** O que a passada fez: devolvidos para a fila dos e-mails e descartados (velhos ou reenviados demais). */
    record Redriven(int moved, int discarded) {}

    private final RabbitTemplate rabbit;
    private final ConfigurableApplicationContext context;
    private final Clock clock;
    private final int max;
    private final IntConsumer exit;

    @Autowired
    DeadLetterRedrive(RabbitTemplate rabbit, ConfigurableApplicationContext context, Clock clock,
                      @Value("${agendai.redrive.max:1000}") int max) {
        this(rabbit, context, clock, max, System::exit);
    }

    DeadLetterRedrive(RabbitTemplate rabbit, ConfigurableApplicationContext context, Clock clock, int max, IntConsumer exit) {
        this.rabbit = rabbit;
        this.context = context;
        this.clock = clock;
        this.max = max;
        this.exit = exit;
    }

    @Override
    public void run(ApplicationArguments args) {
        Redriven r = redrive(max);
        log.info("Reenvio da fila de falhas: {} e-mail(s) devolvido(s) para {}, {} descartado(s) (mais de 7 dias ou {} reenvios)",
                r.moved(), Messaging.EMAIL_QUEUE, r.discarded(), MAX_REDRIVES);
        exit.accept(SpringApplication.exit(context));
    }

    Redriven redrive(int limit) {
        return rabbit.execute(ch -> {
            int waiting = (int) Math.min(limit, ch.messageCount(Messaging.EMAIL_DLQ));   // cabe: limit é int
            int moved = 0;
            int discarded = 0;
            while (moved + discarded < waiting) {
                GetResponse r = ch.basicGet(Messaging.EMAIL_DLQ, false);
                if (r == null) break;
                AMQP.BasicProperties p = r.getProps();
                Map<String, Object> headers = p.getHeaders() == null ? new HashMap<>() : new HashMap<>(p.getHeaders());
                int times = redriven(headers.get(REDRIVEN));
                if (times >= MAX_REDRIVES || expired(p.getTimestamp())) {
                    ch.basicAck(r.getEnvelope().getDeliveryTag(), false);
                    discarded++;
                    continue;
                }
                headers.remove(EmailWorker.ATTEMPT);
                headers.put(REDRIVEN, times + 1);
                ch.basicPublish("", Messaging.EMAIL_QUEUE, p.builder().headers(headers).build(), r.getBody());
                ch.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
                ch.basicAck(r.getEnvelope().getDeliveryTag(), false);
                moved++;
            }
            return new Redriven(moved, discarded);
        });
    }

    /** Sem a hora da publicação (mensagem de antes da 3b2): fica pelo limite de reenvios. */
    boolean expired(Date published) {
        return published != null && published.toInstant().plus(MAX_AGE).isBefore(clock.instant());
    }

    static int redriven(Object header) {
        return header instanceof Number n ? n.intValue() : 0;
    }
}

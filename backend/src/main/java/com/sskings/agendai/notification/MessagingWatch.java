package com.sskings.agendai.notification;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Métricas e alertas dos eventos (papel worker). A cada passada mede o outbox (pendentes e a idade do mais antigo, V11)
 * e as filas, publica os números como métricas (Micrometer: {@code agendai.outbox.pending},
 * {@code agendai.outbox.oldest.age}, {@code agendai.queue.messages} por fila; -1 = não deu para medir) e avisa no log,
 * só quando o estado muda:
 * <ul>
 *   <li>{@code outbox}: o mais antigo pendente passou de {@code agendai.watch.outbox-stuck} — o publicador parou ou
 *   o broker está fora;</li>
 *   <li>{@code dlq}: há mensagens na fila de falhas (reenvio: docs/operacao.md);</li>
 *   <li>{@code unrouted}: há eventos sem fila (tipo novo sem consumidor, binding faltando);</li>
 *   <li>{@code broker}: não deu para medir as filas;</li>
 *   <li>{@code db}: não deu para medir o outbox.</li>
 * </ul>
 * Cada linha de alerta leva o campo {@code agendai.alert} (log em JSON em produção): é por ele que um coletor de log
 * dispara a notificação. Com várias instâncias de worker, cada uma avisa (no painel, agregar por máximo, não por soma).
 * Worker parado não avisa nada: o coletor também precisa alertar quando o worker fica unhealthy ou some do log.
 */
@Slf4j
@Component
@ConditionalOnBooleanProperty(name = "agendai.worker.enabled", matchIfMissing = true)
public class MessagingWatch {

    static final long UNREACHABLE = -2;
    static final List<String> QUEUES = List.of(Messaging.EMAIL_QUEUE, Messaging.REMINDER_QUEUE, Messaging.EMAIL_WAIT,
            Messaging.EMAIL_DLQ, Messaging.UNROUTED);

    /** O que a passada viu. {@code alerts}: os alertas ativos depois dela. */
    public record Status(long pending, Duration oldestAge, Map<String, Long> queues, Set<String> alerts) {}

    @PersistenceContext
    private EntityManager em;

    private final TransactionTemplate tx;
    private final AmqpAdmin admin;
    private final Clock clock;
    private final Duration outboxStuck;
    private final AtomicLong pending = new AtomicLong(-1);
    private final AtomicLong oldestSeconds = new AtomicLong(-1);
    private final Map<String, AtomicLong> queues = new LinkedHashMap<>();
    private Set<String> active = Set.of();

    public MessagingWatch(TransactionTemplate tx, AmqpAdmin admin, MeterRegistry registry, Clock clock,
                          @Value("${agendai.watch.outbox-stuck:PT5M}") Duration outboxStuck) {
        this.tx = tx;
        this.admin = admin;
        this.clock = clock;
        this.outboxStuck = outboxStuck;
        Gauge.builder("agendai.outbox.pending", pending, AtomicLong::get)
                .description("Eventos do outbox ainda não publicados").register(registry);
        Gauge.builder("agendai.outbox.oldest.age", oldestSeconds, AtomicLong::get).baseUnit("seconds")
                .description("Idade do evento pendente mais antigo (0 = nenhum)").register(registry);
        for (String q : QUEUES) {
            AtomicLong n = new AtomicLong(-1);
            queues.put(q, n);
            Gauge.builder("agendai.queue.messages", n, AtomicLong::get).tag("queue", q)
                    .description("Mensagens prontas na fila").register(registry);
        }
    }

    @Scheduled(fixedDelayString = "${agendai.watch.every:PT1M}", initialDelayString = "${agendai.watch.every:PT1M}")
    public synchronized Status run() {
        SortedSet<String> alerts = new TreeSet<>();
        long count = -1;
        Duration age = Duration.ZERO;
        try {
            Object[] row = tx.execute(s -> (Object[]) em.createNativeQuery("SELECT pending, oldest FROM outbox_backlog()").getSingleResult());
            count = ((Number) row[0]).longValue();
            age = row[1] == null ? Duration.ZERO : Duration.between(instant(row[1]), clock.instant());
            oldestSeconds.set(Math.max(0, age.toSeconds()));
        } catch (RuntimeException e) {
            alerts.add("db");
            oldestSeconds.set(-1);
        }
        pending.set(count);
        if (age.compareTo(outboxStuck) > 0) alerts.add("outbox");

        Map<String, Long> seen = new LinkedHashMap<>();
        boolean reachable = true;
        for (Map.Entry<String, AtomicLong> q : queues.entrySet()) {
            long n = reachable ? depth(q.getKey()) : UNREACHABLE;   // broker fora: não espera o tempo limite de cada fila
            reachable = n != UNREACHABLE;
            n = Math.max(n, -1);
            q.getValue().set(n);
            seen.put(q.getKey(), n);
        }
        if (seen.containsValue(-1L)) alerts.add("broker");
        if (seen.get(Messaging.EMAIL_DLQ) > 0) alerts.add("dlq");
        if (seen.get(Messaging.UNROUTED) > 0) alerts.add("unrouted");

        for (String a : alerts) {
            if (!active.contains(a)) {
                log.atWarn().addKeyValue("agendai.alert", a).log("ALERTA {}: {} (pendentes no outbox: {}, mais antigo há {} s, filas: {})",
                        a, describe(a), count, age.toSeconds(), seen);
            }
        }
        for (String a : active) {
            if (!alerts.contains(a)) log.atInfo().addKeyValue("agendai.alert", a).log("Alerta resolvido: {}", a);
        }
        active = Collections.unmodifiableSortedSet(alerts);   // em ordem: o log e quem lê o status veem sempre igual
        return new Status(count, age, seen, active);
    }

    /** Mensagens prontas; -1 se a fila não existe; {@link #UNREACHABLE} se o broker não respondeu. */
    private long depth(String queue) {
        try {
            QueueInformation info = admin.getQueueInfo(queue);
            return info == null ? -1 : info.getMessageCount();
        } catch (RuntimeException e) {
            return UNREACHABLE;
        }
    }

    /** O timestamptz como o Hibernate devolve numa consulta nativa (testado contra o banco). */
    static Instant instant(Object value) {
        return value instanceof Instant i ? i : ((OffsetDateTime) value).toInstant();
    }

    static String describe(String alert) {
        return switch (alert) {
            case "outbox" -> "eventos parados no outbox (publicador parado ou RabbitMQ fora)";
            case "dlq" -> "mensagens na fila de falhas (veja o motivo no log do worker e reenvie: docs/operacao.md)";
            case "unrouted" -> "eventos sem fila em agendai.unrouted (tipo sem consumidor ou binding faltando)";
            case "db" -> "não foi possível medir o outbox no banco";
            default -> "não foi possível medir as filas do RabbitMQ";
        };
    }
}

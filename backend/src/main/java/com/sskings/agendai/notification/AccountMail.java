package com.sskings.agendai.notification;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * E-mails da conta da equipe (recuperação de senha e avisos de segurança), enviados pela API <b>fora da resposta</b>,
 * numa fila curta em memória (ADR-013):
 * <ul>
 *   <li>o tempo da resposta não depende do SMTP nem do banco: o "esqueci a senha" prepara o e-mail (procura a conta,
 *       grava o token) já em segundo plano ({@link #prepareAndSend}) e responde igual com e sem conta;</li>
 *   <li>{@link #sendAfterCommit} só manda depois do commit: transação desfeita não avisa o que não aconteceu;</li>
 *   <li>falha do provedor não desfaz a operação (a senha redefinida continua redefinida) e vai ao log sem o endereço.</li>
 * </ul>
 * Não passa pelo outbox de propósito: o link de redefinir senha é uma credencial e não fica em claro no banco nem no
 * disco do RabbitMQ. O preço (risco aceito, docs/seguranca.md): a API reiniciar com e-mail na fila o perde — a pessoa
 * pede de novo.
 */
@Slf4j
@Component
public class AccountMail {

    static final int THREADS = 2;
    static final int QUEUE = 100;

    /** Um e-mail de texto puro. */
    public record Message(String to, String subject, String text) {}

    private final Mailer mailer;
    private final ExecutorService executor;

    @Autowired
    AccountMail(Mailer mailer) {
        this(mailer, executor());
    }

    AccountMail(Mailer mailer, ExecutorService executor) {
        this.mailer = mailer;
        this.executor = executor;
    }

    /**
     * Duas linhas de envio (um provedor lento não segura a fila inteira), fila de {@value #QUEUE}: com o SMTP lento
     * (até ~13 s por e-mail pelos tempos limite), o último da fila ainda sai dentro dos 30 min do link.
     */
    static ThreadPoolExecutor executor() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(THREADS, THREADS, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(QUEUE),
                r -> {
                    Thread t = new Thread(r, "account-mail");
                    t.setDaemon(true);
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    /** Manda depois do commit da transação atual (ou já, se não houver transação). */
    public void sendAfterCommit(Message message) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    prepareAndSend(() -> Optional.of(message));
                }
            });
        } else {
            prepareAndSend(() -> Optional.of(message));
        }
    }

    /**
     * Em segundo plano: prepara (a preparação abre a própria transação, se precisar) e manda o que ela devolver — ou
     * nada. Falha na preparação também vai ao log sem dado pessoal.
     */
    public void prepareAndSend(Supplier<Optional<Message>> preparation) {
        try {
            executor.execute(() -> {
                try {
                    preparation.get().ifPresent(m -> mailer.send(m.to(), m.subject(), m.text()));
                } catch (RuntimeException e) {
                    log.warn("E-mail da conta não enviado: {}", e.getClass().getSimpleName());
                }
            });
        } catch (RejectedExecutionException e) {
            log.warn("E-mail da conta descartado: fila cheia ({}) ou API encerrando", QUEUE);
        }
    }

    /** Ao desligar, espera um pouco os e-mails já na fila; o que sobrar vai ao log como perdido (só a contagem). */
    @PreDestroy
    void shutdown() throws InterruptedException {
        executor.shutdown();
        if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
            log.warn("E-mails da conta perdidos ao desligar: {}", executor.shutdownNow().size());
        }
    }
}

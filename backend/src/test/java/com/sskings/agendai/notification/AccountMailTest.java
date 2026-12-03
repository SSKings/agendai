package com.sskings.agendai.notification;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** E-mails da conta: depois do commit, fora da requisição, sem derrubar nada quando o provedor ou a fila falham. */
@ExtendWith(OutputCaptureExtension.class)
class AccountMailTest {

    private static final AccountMail.Message MSG = new AccountMail.Message("segredo@x.com", "Assunto", "texto");
    private final Mailer mailer = mock(Mailer.class);

    @AfterEach
    void clearSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    @DisplayName("Com transação: nada sai antes do commit; sai depois dele, numa linha própria (daemon, 'account-mail')")
    void afterCommitOnly() throws Exception {
        AtomicReference<Thread> sender = new AtomicReference<>();
        doAnswer(inv -> { sender.set(Thread.currentThread()); return null; }).when(mailer).send(any(), any(), any());
        AccountMail mail = new AccountMail(mailer);
        TransactionSynchronizationManager.initSynchronization();
        mail.sendAfterCommit(MSG);
        verifyNoInteractions(mailer);
        var syncs = TransactionSynchronizationManager.getSynchronizations();
        assertThat(syncs).hasSize(1);
        syncs.get(0).afterCommit();
        verify(mailer, timeout(5000)).send("segredo@x.com", "Assunto", "texto");
        mail.shutdown();
        assertThat(sender.get().getName()).isEqualTo("account-mail");
        assertThat(sender.get().isDaemon()).as("não segura o desligamento da JVM").isTrue();
    }

    @Test
    @DisplayName("Sem transação: sai já (na fila); provedor fora não escapa da fila e vai ao log sem o endereço")
    void noTransactionAndFailure(CapturedOutput out) throws Exception {
        doThrow(new IllegalStateException("smtp")).when(mailer).send(any(), any(), any());
        AccountMail mail = new AccountMail(mailer);
        mail.sendAfterCommit(MSG);
        verify(mailer, timeout(5000)).send("segredo@x.com", "Assunto", "texto");
        mail.shutdown();
        assertThat(out.getAll()).contains("E-mail da conta não enviado: IllegalStateException").doesNotContain("segredo@x.com");
    }

    @Test
    @DisplayName("Preparação em segundo plano: sem mensagem, nada sai; falha na preparação vai ao log e não derruba a fila")
    void preparation(CapturedOutput out) throws Exception {
        AccountMail mail = new AccountMail(mailer);
        CountDownLatch ran = new CountDownLatch(2);
        mail.prepareAndSend(() -> { ran.countDown(); return Optional.empty(); });
        mail.prepareAndSend(() -> { ran.countDown(); throw new IllegalArgumentException("banco"); });
        assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
        mail.shutdown();
        verifyNoInteractions(mailer);
        assertThat(out.getAll()).contains("E-mail da conta não enviado: IllegalArgumentException");
    }

    @Test
    @DisplayName("Fila cheia ou API encerrando: o e-mail é descartado com aviso, sem erro para quem pediu")
    void rejected(CapturedOutput out) throws Exception {
        ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        AccountMail mail = new AccountMail(mailer, executor);
        mail.shutdown();
        assertThatCode(() -> mail.sendAfterCommit(MSG)).doesNotThrowAnyException();
        verifyNoInteractions(mailer);
        assertThat(out.getAll()).contains("E-mail da conta descartado");
    }

    @Test
    @DisplayName("Ao desligar: espera o que está na fila; o que não coube no prazo vai ao log só como contagem")
    void shutdown(CapturedOutput out) throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(inv -> { release.await(5, TimeUnit.SECONDS); return null; }).when(mailer).send(any(), any(), any());
        AccountMail mail = new AccountMail(mailer);
        mail.sendAfterCommit(MSG);
        Thread releaser = new Thread(() -> { sleep(300); release.countDown(); });
        releaser.start();
        mail.shutdown();
        verify(mailer).send("segredo@x.com", "Assunto", "texto");
        assertThat(out.getAll()).doesNotContain("perdidos");

        ExecutorService stuck = mock(ExecutorService.class);
        when(stuck.awaitTermination(10, TimeUnit.SECONDS)).thenReturn(false);
        when(stuck.shutdownNow()).thenReturn(java.util.List.of(() -> {}, () -> {}));
        new AccountMail(mailer, stuck).shutdown();
        assertThat(out.getAll()).contains("E-mails da conta perdidos ao desligar: 2");
    }

    @Test
    @DisplayName("Fila: duas linhas de envio, até 100 esperando, linhas ociosas encerram")
    void pool() {
        ThreadPoolExecutor pool = AccountMail.executor();
        assertThat(pool.getCorePoolSize()).isEqualTo(2);
        assertThat(pool.getMaximumPoolSize()).isEqualTo(2);
        assertThat(pool.getQueue().remainingCapacity()).isEqualTo(100);
        assertThat(pool.allowsCoreThreadTimeOut()).isTrue();
        pool.shutdown();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    @DisplayName("Falha passageira do provedor: tenta de novo (até 3 vezes) antes de desistir")
    void retries(CapturedOutput out) throws Exception {
        doThrow(new IllegalStateException("fora")).doNothing().when(mailer).send(any(), any(), any());
        AccountMail mail = new AccountMail(mailer, java.util.concurrent.Executors.newSingleThreadExecutor(), java.time.Duration.ofMillis(1));
        mail.sendWithRetry(MSG);
        verify(mailer, org.mockito.Mockito.times(2)).send("segredo@x.com", "Assunto", "texto");

        Mailer down = mock(Mailer.class);
        doThrow(new IllegalStateException("fora")).when(down).send(any(), any(), any());
        AccountMail failing = new AccountMail(down, java.util.concurrent.Executors.newSingleThreadExecutor(), java.time.Duration.ofMillis(1));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> failing.sendWithRetry(MSG)).isInstanceOf(IllegalStateException.class);
        verify(down, org.mockito.Mockito.times(AccountMail.ATTEMPTS)).send(any(), any(), any());

        Thread.currentThread().interrupt();   // interrompido na espera: não trava, segue para a próxima tentativa
        Mailer once = mock(Mailer.class);
        doThrow(new IllegalStateException("fora")).doNothing().when(once).send(any(), any(), any());
        new AccountMail(once, java.util.concurrent.Executors.newSingleThreadExecutor(), java.time.Duration.ofSeconds(5)).sendWithRetry(MSG);
        org.assertj.core.api.Assertions.assertThat(Thread.interrupted()).as("a interrupção foi preservada").isTrue();
        mail.shutdown();
        failing.shutdown();
    }
}

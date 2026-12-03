package com.sskings.agendai.notification;

import com.sskings.agendai.db.ClusterLock;
import com.sskings.agendai.support.IntegrationTest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Limpeza dos eventos (V11) contra o banco: o que sai, o que fica, o piso do banco e uma instância por vez. */
@ExtendWith(OutputCaptureExtension.class)
class EventsCleanupTest extends IntegrationTest {

    @Autowired EventsCleanup cleanup;
    @Autowired TransactionTemplate tx;
    @Autowired ClusterLock lock;
    @PersistenceContext EntityManager em;

    String tenant;

    UUID published(Duration createdAgo, Duration publishedAgo) throws Exception {
        if (tenant == null) tenant = register().tenantId();
        UUID id = UUID.randomUUID();
        ownerSql("INSERT INTO outbox_events (id, tenant_id, type, payload, created_at, published_at) VALUES (?::uuid, ?::uuid, ?, NULL, ?, ?)",
                id.toString(), tenant, Messaging.EMAIL, Timestamp.from(clock.instant().minus(createdAgo)),
                Timestamp.from(clock.instant().minus(publishedAgo)));
        return id;
    }

    UUID published(Duration ago) throws Exception {
        return published(ago, ago);
    }

    UUID processed(Duration ago) throws Exception {
        UUID id = UUID.randomUUID();
        ownerSql("INSERT INTO processed_events (consumer, event_id, processed_at) VALUES ('email', ?::uuid, ?)",
                id.toString(), Timestamp.from(clock.instant().minus(ago)));
        return id;
    }

    boolean outboxHas(UUID id) throws Exception {
        return ownerCount("SELECT count(*) FROM outbox_events WHERE id = ?::uuid", id.toString()) == 1;
    }

    boolean processedHas(UUID id) throws Exception {
        return ownerCount("SELECT count(*) FROM processed_events WHERE event_id = ?::uuid", id.toString()) == 1;
    }

    EventsCleanup sized(int batch, int maxBatches) {
        EventsCleanup c = new EventsCleanup(tx, lock, clock, Duration.ofDays(7), Duration.ofDays(14), batch, maxBatches);
        ReflectionTestUtils.setField(c, "em", em);
        return c;
    }

    @Test
    @DisplayName("Sai: publicado há mais de 7 dias e id processado há mais de 14; ficam os mais novos, e o log conta")
    void purges(CapturedOutput out) throws Exception {
        cleanup.run();   // o que outros testes deixaram vencido
        UUID oldPub = published(Duration.ofDays(8));
        UUID newPub = published(Duration.ofDays(6));
        UUID oldDone = processed(Duration.ofDays(15));
        UUID newDone = processed(Duration.ofDays(13));
        assertThat(cleanup.run()).isEqualTo(new EventsCleanup.Pass(true, 1, 1));
        assertThat(outboxHas(oldPub)).isFalse();
        assertThat(outboxHas(newPub)).isTrue();
        assertThat(processedHas(oldDone)).isFalse();
        assertThat(processedHas(newDone)).isTrue();
        assertThat(out.getOut()).contains("Limpeza dos eventos: 1 publicados, 1 ids processados");
    }

    @Test
    @DisplayName("Conta a data da publicação, não a da criação: criado há 30 dias e publicado ontem fica")
    void byPublishedAt() throws Exception {
        cleanup.run();
        UUID late = published(Duration.ofDays(30), Duration.ofDays(1));
        assertThat(cleanup.run()).isEqualTo(new EventsCleanup.Pass(true, 0, 0));
        assertThat(outboxHas(late)).isTrue();
    }

    @Test
    @DisplayName("Outra instância limpando (trava): esta pula a passada, não apaga nada e não escreve no log")
    void oneAtATime(CapturedOutput out) throws Exception {
        cleanup.run();
        UUID old = published(Duration.ofDays(9));
        int before = out.getOut().split("Limpeza dos eventos", -1).length;
        try (Connection other = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement st = other.createStatement()) {
            try (PreparedStatement hold = other.prepareStatement("SELECT pg_advisory_lock(?, hashtext(?))")) {
                hold.setInt(1, ClusterLock.APP);
                hold.setString(2, EventsCleanup.LOCK);
                hold.execute();
            }
            assertThat(cleanup.run()).isEqualTo(new EventsCleanup.Pass(false, 0, 0));
            assertThat(outboxHas(old)).isTrue();
            // solta a trava antes de fechar: o fechamento da conexão não espera o servidor encerrar a sessão, e a
            // próxima passada (logo abaixo) podia ainda encontrar a trava (falha intermitente no CI)
            try (PreparedStatement release = other.prepareStatement("SELECT pg_advisory_unlock(?, hashtext(?))")) {
                release.setInt(1, ClusterLock.APP);
                release.setString(2, EventsCleanup.LOCK);
                release.execute();
            }
        }
        assertThat(out.getOut().split("Limpeza dos eventos", -1)).hasSize(before);
        assertThat(cleanup.run()).isEqualTo(new EventsCleanup.Pass(true, 1, 0));
        assertThat(outboxHas(old)).isFalse();
    }

    @Test
    @DisplayName("Lotes: repete até vir incompleto; chegou ao teto com lotes cheios, para e avisa que não acompanhou")
    void batched(CapturedOutput out) throws Exception {
        cleanup.run();
        for (int i = 0; i < 3; i++) {
            published(Duration.ofDays(10 + i));
            processed(Duration.ofDays(20 + i));
        }
        assertThat(sized(1, 2).run()).isEqualTo(new EventsCleanup.Pass(true, 2, 2));
        assertThat(out.getOut()).contains("Limpeza dos eventos não acompanhou: 2 lotes cheios");
        assertThat(sized(1, 5).run()).as("o resto, e para no lote vazio").isEqualTo(new EventsCleanup.Pass(true, 1, 1));
        assertThat(out.getOut().split("não acompanhou", -1)).hasSize(2);
    }

    @Test
    @DisplayName("As funções: lote nulo ou zero vira 1; o corte é estrito (publicado no instante do corte fica)")
    void functionBounds() throws Exception {
        cleanup.run();
        Instant cut = clock.instant().minus(Duration.ofDays(7));
        published(Duration.ofDays(30));
        published(Duration.ofDays(31));
        UUID atCut = published(Duration.ofDays(7));
        assertThat(ownerCount("SELECT outbox_purge(?, NULL)", Timestamp.from(cut))).isEqualTo(1);
        assertThat(ownerCount("SELECT outbox_purge(?, 0)", Timestamp.from(cut))).isEqualTo(1);
        assertThat(ownerCount("SELECT outbox_purge(?, 100)", Timestamp.from(cut))).isZero();
        assertThat(outboxHas(atCut)).isTrue();
        processed(Duration.ofDays(30));
        processed(Duration.ofDays(31));
        assertThat(ownerCount("SELECT processed_events_purge(?, NULL)", Timestamp.from(cut))).isEqualTo(1);
        assertThat(ownerCount("SELECT processed_events_purge(?, 0)", Timestamp.from(cut))).isEqualTo(1);
    }

    @Test
    @DisplayName("Piso no banco: chamada com corte no futuro não apaga publicado de hoje nem id processado há 9 dias")
    void databaseFloor() throws Exception {
        if (tenant == null) tenant = register().tenantId();
        UUID today = UUID.randomUUID();
        ownerSql("INSERT INTO outbox_events (id, tenant_id, type, payload, created_at, published_at) VALUES (?::uuid, ?::uuid, ?, NULL, now(), now())",
                today.toString(), tenant, Messaging.EMAIL);
        UUID recent = UUID.randomUUID();
        ownerSql("INSERT INTO processed_events (consumer, event_id, processed_at) VALUES ('email', ?::uuid, now() - interval '9 days')",
                recent.toString());
        ownerCount("SELECT outbox_purge(now() + interval '1 day', 10000)");
        ownerCount("SELECT processed_events_purge('infinity', 10000)");
        assertThat(outboxHas(today)).isTrue();
        assertThat(processedHas(recent)).as("a idempotência sobrevive a um 'apague tudo'").isTrue();
    }

    @Test
    @DisplayName("Pendente nunca sai, por mais velho que seja (espera o broker voltar)")
    void pendingStays() throws Exception {
        String t = register().tenantId();
        try (Connection c = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
            c.setAutoCommit(false);   // não confirma: o publicador nem chega a ver
            try (PreparedStatement insert = c.prepareStatement("INSERT INTO outbox_events (id, tenant_id, type, payload, created_at)"
                    + " VALUES (gen_random_uuid(), ?::uuid, ?, '{}', now() - interval '90 days')");
                 Statement st = c.createStatement();
                 PreparedStatement count = c.prepareStatement("SELECT count(*) FROM outbox_events WHERE tenant_id = ?::uuid AND published_at IS NULL")) {
                insert.setString(1, t);
                insert.setString(2, Messaging.EMAIL);
                insert.executeUpdate();
                st.execute("SELECT outbox_purge('infinity', 10000)");
                count.setString(1, t);
                try (ResultSet rs = count.executeQuery()) {
                    rs.next();
                    assertThat(rs.getLong(1)).isEqualTo(1);
                }
            } finally {
                c.rollback();
            }
        }
    }
}

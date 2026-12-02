package com.sskings.agendai.booking;

import com.sskings.agendai.db.ClusterLock;
import com.sskings.agendai.notification.Messaging;
import com.sskings.agendai.notification.Outbox;
import com.sskings.agendai.support.IntegrationTest;
import com.sskings.agendai.support.MailBox;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Lembretes 24 h e 2 h antes (V13) contra o banco, o RabbitMQ e o Mailpit de verdade. A função usa o relógio do
 * banco (quem chama não escolhe a hora): cada teste cria os agendamentos numa segunda de 2027 (o painel valida contra
 * o relógio da aplicação) e os põe a uma distância do agora do banco. O que NÃO deve sair é conferido no registro
 * (reminders_sent) e no outbox, não esperando o e-mail não chegar; cada teste tem o seu estabelecimento.
 */
class RemindersTest extends IntegrationTest {

    @Autowired Reminders reminders;
    @Autowired MailBox mail;
    @Autowired TransactionTemplate tx;
    @Autowired Outbox outbox;
    @Autowired ClusterLock lock;
    @PersistenceContext EntityManager em;

    record Shop(String tenantId, String token, String base, String service, String professional) {}

    record Booked(String id, String phone) {}

    int slot;

    Shop shop() throws Exception {
        Session ana = register("Ana Souza", email(), "Barbearia " + UUID.randomUUID().toString().substring(0, 8));
        String base = "/api/tenants/" + ana.tenantId();
        String corte = body(call(post(base + "/services"), ana.token(), Map.of("name", "Corte", "durationMinutes", 30,
                "bufferMinutes", 0, "priceCents", 4500, "active", true))).get("id").asString();
        String joao = body(call(post(base + "/professionals"), ana.token(), Map.of("name", "João", "active", true,
                "serviceIds", List.of(corte)))).get("id").asString();
        call(put(base + "/professionals/" + joao + "/working-hours"), ana.token(),
                Map.of("intervals", List.of(Map.of("weekday", 1, "start", "08:00", "end", "20:00"))));
        return new Shop(ana.tenantId(), ana.token(), base, corte, joao);
    }

    static String phone() {
        return "119" + String.format("%08d", Math.floorMod(UUID.randomUUID().getMostSignificantBits(), 100_000_000L));
    }

    /** Agendamento pelo painel (o próximo horário livre da segunda 01/03/2027), com o cliente do telefone dado. */
    Booked book(Shop s, String phone, String customerEmail) throws Exception {
        Map<String, Object> customer = new HashMap<>(Map.of("name", "Carla Dias", "phone", phone));
        if (customerEmail != null) customer.put("email", customerEmail);
        String start = "2027-03-01T" + String.format("%02d:%02d", 8 + slot / 2, slot % 2 * 30);
        slot++;
        MockHttpServletResponse r = call(post(s.base() + "/bookings"), s.token(), Map.of("professionalId", s.professional(),
                "serviceId", s.service(), "start", start, "customer", customer));
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(201);
        return new Booked(body(r).get("id").asString(), phone);
    }

    Booked book(Shop s, String customerEmail) throws Exception {
        return book(s, phone(), customerEmail);
    }

    /**
     * O atendimento passa a começar daqui a {@code until} no relógio do banco, com 1 minuto de duração (horários
     * próximos dos limites, do mesmo profissional, sem sobreposição).
     */
    void startsIn(Booked b, Duration until) throws Exception {
        ownerSql("""
                UPDATE bookings SET starts_at = now() + make_interval(secs => ?), ends_at = now() + make_interval(secs => ?),
                       blocked_until = now() + make_interval(secs => ?) WHERE id = ?::uuid""",
                until.toSeconds(), until.plusMinutes(1).toSeconds(), until.plusMinutes(1).toSeconds(), b.id());
    }

    /** Como a página grava: origem PUBLIC, o contato de quem confirmou o código, confirmado até {@code ago} atrás. */
    void asPublic(Booked b, String contactEmail, String contactName, Duration confirmedAgo) throws Exception {
        ownerSql("UPDATE bookings SET source = 'PUBLIC', contact_email = ?, contact_name = ?, pending_until = now() - make_interval(secs => ?) "
                + "WHERE id = ?::uuid", contactEmail, contactName, confirmedAgo.toSeconds(), b.id());
    }

    /** Outro agendamento do mesmo cliente, pela página: confirmado com o código (verifica o e-mail) ou não. */
    void publicAttempt(Shop s, Booked of, String contactEmail, String status) throws Exception {
        Booked other = book(s, of.phone(), null);
        ownerSql("UPDATE bookings SET source = 'PUBLIC', contact_email = ?, contact_name = 'Carla', status = ? WHERE id = ?::uuid",
                contactEmail, status, other.id());
    }

    long sent(Booked b, String kind) throws Exception {
        return ownerCount("SELECT count(*) FROM reminders_sent WHERE booking_id = ?::uuid AND kind = ?", b.id(), kind);
    }

    /** Avisos de lembrete gravados no outbox para o estabelecimento (ficam depois de publicados): prova "um só". */
    long queued(Shop s) throws Exception {
        return ownerCount("SELECT count(*) FROM outbox_events WHERE tenant_id = ?::uuid AND type = ?", s.tenantId(), Messaging.REMINDER);
    }

    Connection superuser() throws Exception {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    static List<String> claim(Connection c) throws Exception {
        List<String> ids = new ArrayList<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT booking_id FROM reminders_claim(500)")) {
            while (rs.next()) ids.add(rs.getString(1));
        }
        return ids;
    }

    @Test
    @DisplayName("24 h antes e 2 h antes, um e-mail cada, pela fila dos lembretes; rodar de novo não repete")
    void twentyFourThenTwo() throws Exception {
        Shop s = shop();
        String to = email();
        Booked b = book(s, to);
        publicAttempt(s, b, to, "CONFIRMED");
        startsIn(b, Duration.ofHours(23));
        reminders.run();
        reminders.run();
        assertThat(mail.awaitTextTo(to, "Lembrete do seu agendamento")).contains("Olá, Carla Dias!").contains("Corte com João")
                .contains("link pessoal").contains("Não quer mais lembretes de Barbearia").contains("/lembretes#");
        java.util.regex.Matcher url = java.util.regex.Pattern.compile("http\\S+/lembretes#[0-9a-f]{64}")
                .matcher(mail.awaitTextTo(to, "Lembrete do seu agendamento"));
        assertThat(url.find()).isTrue();
        assertThat(mail.headerTo(to, "Lembrete do seu agendamento", "List-Unsubscribe")).as("o mesmo link do texto")
                .isEqualTo("<" + url.group() + ">");
        assertThat(queued(s)).as("um aviso no outbox, não dois").isEqualTo(1);
        startsIn(b, Duration.ofMinutes(119));
        reminders.run();
        reminders.run();
        assertThat(mail.awaitTextTo(to, "daqui a pouco")).contains("Seu atendimento é daqui a pouco");
        assertThat(sent(b, "24h")).isEqualTo(1);
        assertThat(sent(b, "2h")).isEqualTo(1);
        assertThat(queued(s)).isEqualTo(2);
    }

    @Test
    @DisplayName("Pelo painel, só para e-mail verificado: o digitado pela equipe, ou o deixado por reserva nunca confirmada, não recebe")
    void panelNeedsVerifiedEmail() throws Exception {
        Shop s = shop();
        Booked typed = book(s, email());                       // e-mail só digitado no painel
        String attacker = email();
        Booked victim = book(s, null);                          // a vítima, cadastrada sem e-mail
        publicAttempt(s, victim, attacker, "EXPIRED");          // alguém começou uma reserva com o telefone dela e não confirmou
        ownerSql("UPDATE customers SET email = ? WHERE id = (SELECT customer_id FROM bookings WHERE id = ?::uuid)", attacker, victim.id());
        startsIn(typed, Duration.ofHours(20));
        startsIn(victim, Duration.ofHours(21));
        reminders.run();
        assertThat(sent(typed, "24h")).as("marcado, sem destinatário").isEqualTo(1);
        assertThat(sent(victim, "24h")).isEqualTo(1);
        assertThat(queued(s)).as("ninguém recebe").isZero();
    }

    @Test
    @DisplayName("Pela página, confirmado já dentro da janela: sem o de 24 h (acabou de receber a confirmação), com o de 2 h")
    void publicInsideWindow() throws Exception {
        Shop s = shop();
        String to = email();
        Booked b = book(s, null);
        startsIn(b, Duration.ofHours(19));
        asPublic(b, to, "Bia", Duration.ofHours(1));            // confirmado 1 h atrás: a janela de 24 h já estava aberta
        reminders.run();
        assertThat(sent(b, "24h")).isZero();
        startsIn(b, Duration.ofMinutes(90));
        reminders.run();
        assertThat(mail.awaitTextTo(to, "daqui a pouco")).contains("Olá, Bia!");
        assertThat(sent(b, "2h")).isEqualTo(1);
    }

    @Test
    @DisplayName("Pela página: confirmado dentro da janela de 2 h, nem esse; antes da de 24 h, sai; remarcação (sem pendente) conta a criação")
    void publicConfirmationTime() throws Exception {
        Shop s = shop();
        Booked late = book(s, null);
        startsIn(late, Duration.ofMinutes(60));
        asPublic(late, email(), "Leo", Duration.ofMinutes(10));
        String early = email();
        Booked onTime = book(s, null);
        startsIn(onTime, Duration.ofHours(22));
        asPublic(onTime, early, "Rui", Duration.ofDays(3));
        Booked rescheduled = book(s, null);
        startsIn(rescheduled, Duration.ofHours(23));
        ownerSql("UPDATE bookings SET source = 'PUBLIC', contact_email = ?, contact_name = 'Zé', pending_until = NULL, created_at = now() "
                + "WHERE id = ?::uuid", email(), rescheduled.id());
        reminders.run();
        assertThat(sent(late, "2h")).isZero();
        assertThat(sent(onTime, "24h")).isEqualTo(1);
        assertThat(mail.awaitTextTo(early, "Lembrete do seu agendamento")).contains("Olá, Rui!");
        assertThat(sent(rescheduled, "24h")).as("remarcado agora: acabou de receber a confirmação").isZero();
    }

    @Test
    @DisplayName("Reserva pela página: vai para quem confirmou o código, não para o e-mail do cadastro (pode ser outra pessoa)")
    void publicContactIsTheRecipient() throws Exception {
        Shop s = shop();
        String registered = email();
        String contact = email();
        Booked b = book(s, registered);
        publicAttempt(s, b, registered, "CONFIRMED");          // o do cadastro também é verificado, e mesmo assim não recebe
        startsIn(b, Duration.ofHours(23));
        asPublic(b, contact, "Maria do link", Duration.ofDays(3));
        reminders.run();
        assertThat(mail.awaitTextTo(contact, "Lembrete do seu agendamento")).contains("Olá, Maria do link!");
        assertThat(queued(s)).as("o mesmo evento: um destinatário só").isEqualTo(1);
    }

    @Test
    @DisplayName("Cancelado ou pendente: nada; sem e-mail: marcado, sem aviso, e não segura os seguintes; já começou: tarde demais")
    void skips() throws Exception {
        Shop s = shop();
        Booked cancelled = book(s, email());
        Booked pending = book(s, null);
        Booked noEmail = book(s, null);
        String next = email();
        Booked after = book(s, next);
        publicAttempt(s, after, next, "CONFIRMED");
        Booked started = book(s, email());
        ownerSql("UPDATE bookings SET status = 'CANCELLED' WHERE id = ?::uuid", cancelled.id());
        ownerSql("UPDATE bookings SET status = 'PENDING', source = 'PUBLIC', contact_email = ?, pending_until = now() + interval '5 minutes', "
                + "code_hash = 'x', access_hash = 'y' WHERE id = ?::uuid", email(), pending.id());
        startsIn(cancelled, Duration.ofHours(20));
        startsIn(pending, Duration.ofMinutes(60));
        startsIn(noEmail, Duration.ofHours(21));
        startsIn(after, Duration.ofHours(22));
        startsIn(started, Duration.ofMinutes(-1));
        reminders.run();
        assertThat(sent(cancelled, "24h")).isZero();
        assertThat(sent(pending, "2h")).isZero();
        assertThat(sent(noEmail, "24h")).as("marcado, para não ser visto de novo").isEqualTo(1);
        assertThat(sent(after, "24h")).isEqualTo(1);
        assertThat(sent(started, "2h")).as("já começou").isZero();
        assertThat(mail.awaitTextTo(next, "Lembrete do seu agendamento")).isNotNull();
    }

    @Test
    @DisplayName("Janelas, perto dos limites: 24h começa em até 24 h; abaixo de 6 h o de 24 h não sai; entre 2 h e 6 h nada; 2h em até 2 h")
    void windowBoundaries() throws Exception {
        Shop s = shop();
        Booked beyond = book(s, email());
        Booked inside24 = book(s, email());
        Booked near6 = book(s, email());
        Booked past6 = book(s, email());
        Booked between = book(s, email());
        Booked inside2 = book(s, email());
        startsIn(beyond, Duration.ofHours(24).plusMinutes(2));
        startsIn(inside24, Duration.ofHours(24).minusMinutes(2));
        startsIn(near6, Duration.ofHours(6).minusMinutes(2));
        startsIn(past6, Duration.ofHours(6).plusMinutes(2));
        startsIn(between, Duration.ofHours(2).plusMinutes(2));
        startsIn(inside2, Duration.ofHours(2).minusMinutes(2));
        reminders.run();
        assertThat(sent(beyond, "24h")).as("24 h e 2 min: ainda não").isZero();
        assertThat(sent(inside24, "24h")).as("24 h menos 2 min").isEqualTo(1);
        assertThat(sent(near6, "24h") + sent(near6, "2h")).as("menos de 6 h: perto do de 2 h, o de 24 h não sai").isZero();
        assertThat(sent(past6, "24h")).as("6 h e 2 min: ainda é o de 24 h").isEqualTo(1);
        assertThat(sent(between, "2h")).as("2 h e 2 min: ainda não").isZero();
        assertThat(sent(inside2, "2h")).as("2 h menos 2 min").isEqualTo(1);
    }

    @Test
    @DisplayName("Lote pequeno com mais vencidos que o lote: a passada pega todos (o já lembrado não ocupa lugar no lote)")
    void smallBatchesDrain() throws Exception {
        Shop s = shop();
        List<Booked> all = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Booked b = book(s, email());
            startsIn(b, Duration.ofHours(20 + i));
            all.add(b);
        }
        Reminders tiny = new Reminders(tx, outbox, lock, clock, 1, 10, "https://agendai.app");
        ReflectionTestUtils.setField(tiny, "em", em);
        tiny.run();
        for (Booked b : all) assertThat(sent(b, "24h")).as(b.id()).isEqualTo(1);
    }

    @Test
    @DisplayName("Reivindicado por uma instância: a outra pula sem esperar a trava; se a primeira desfaz, o lembrete volta")
    void skipLockedAndRollback() throws Exception {
        Shop s = shop();
        Booked b = book(s, email());
        startsIn(b, Duration.ofHours(20));
        try (Connection a = superuser(); Connection other = superuser()) {
            a.setAutoCommit(false);
            other.setAutoCommit(false);
            try (Statement st = other.createStatement()) {
                st.execute("SET lock_timeout = '1s'");
            }
            assertThat(claim(a)).contains(b.id());
            assertThat(claim(other)).as("travado pela outra: pulado, sem erro de espera").doesNotContain(b.id());
            other.rollback();
            a.rollback();
            assertThat(claim(other)).as("a primeira desfez: volta para a fila").contains(b.id());
            other.rollback();
        }
        assertThat(sent(b, "24h")).as("nada ficou marcado").isZero();
    }

    @Test
    @DisplayName("O aviso não entra no outbox (erro): a transação desfaz e o lembrete não fica marcado; na próxima, sai")
    void failedEnqueueReturns() throws Exception {
        Shop s = shop();
        String to = email();
        Booked b = book(s, to);
        publicAttempt(s, b, to, "CONFIRMED");
        startsIn(b, Duration.ofHours(20));
        Outbox broken = mock(Outbox.class);
        doThrow(new IllegalStateException("outbox fora")).when(broken).reminderFromJob(any(), any(), any(), any(), any());
        Reminders failing = new Reminders(tx, broken, lock, clock, 500, 1, "https://agendai.app");
        ReflectionTestUtils.setField(failing, "em", em);
        assertThatThrownBy(failing::run).isInstanceOf(IllegalStateException.class);
        assertThat(sent(b, "24h")).isZero();
        reminders.run();
        assertThat(sent(b, "24h")).isEqualTo(1);
        assertThat(mail.awaitTextTo(to, "Lembrete do seu agendamento")).isNotNull();
    }

    @Test
    @DisplayName("Várias instâncias ao mesmo tempo, em lotes de 1: cada lembrete uma vez só (contado no outbox)")
    void concurrentInstances() throws Exception {
        Shop s = shop();
        List<Booked> all = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String to = email();
            Booked b = book(s, to);
            publicAttempt(s, b, to, "CONFIRMED");
            startsIn(b, Duration.ofHours(18).plusMinutes(40L * i));
            all.add(b);
        }
        Reminders one = new Reminders(tx, outbox, lock, clock, 1, 50, "https://agendai.app");   // lotes de 1: as instâncias se intercalam
        ReflectionTestUtils.setField(one, "em", em);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Callable<Integer>> runs = List.of(one::run, one::run, one::run, one::run);
            for (Future<Integer> f : pool.invokeAll(runs)) f.get();
        } finally {
            pool.shutdown();
        }
        for (Booked b : all) assertThat(sent(b, "24h")).isEqualTo(1);
        assertThat(queued(s)).as("cinco lembretes, cinco avisos").isEqualTo(5);
    }

    @Test
    @DisplayName("Descadastrado deste estabelecimento: marcado e sem aviso (outra caixa no e-mail conta igual); o de outro estabelecimento não pesa")
    void optedOutGetsNothing() throws Exception {
        Shop s = shop();
        String to = email();
        Booked b = book(s, to);
        publicAttempt(s, b, to, "CONFIRMED");
        Shop other = shop();
        String to2 = email();
        Booked b2 = book(other, to2);
        publicAttempt(other, b2, to2, "CONFIRMED");
        ownerSql("INSERT INTO reminder_opt_outs (tenant_id, channel, address_hash, created_at) VALUES (?::uuid, 'email', reminder_address_hash(?), now())",
                s.tenantId(), "  " + to.toUpperCase() + " ");
        ownerSql("INSERT INTO reminder_opt_outs (tenant_id, channel, address_hash, created_at) VALUES (?::uuid, 'email', reminder_address_hash(?), now())",
                s.tenantId(), to2);
        String other2 = email();
        Booked stays = book(s, other2);
        publicAttempt(s, stays, other2, "CONFIRMED");
        startsIn(b, Duration.ofHours(20));
        startsIn(b2, Duration.ofHours(21));
        startsIn(stays, Duration.ofHours(22));
        reminders.run();
        assertThat(sent(b, "24h")).isEqualTo(1);
        assertThat(queued(s)).as("o descadastrado não; o outro cliente do mesmo estabelecimento, sim").isEqualTo(1);
        assertThat(mail.awaitTextTo(other2, "Lembrete do seu agendamento")).isNotNull();
        assertThat(queued(other)).as("o descadastro é por estabelecimento").isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM reminder_links WHERE tenant_id = ?::uuid", s.tenantId()))
                .as("link só para quem recebe").isEqualTo(1);
    }

    @Test
    @DisplayName("O link do e-mail descadastra pela página: o de 2 h não sai mais; desfeito, volta")
    void emailLinkWorks() throws Exception {
        Shop s = shop();
        String to = email();
        Booked b = book(s, to);
        publicAttempt(s, b, to, "CONFIRMED");
        startsIn(b, Duration.ofHours(20));
        reminders.run();
        String text = mail.awaitTextTo(to, "Lembrete do seu agendamento");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("/agendar/([^/]+)/lembretes#([0-9a-f]{64})").matcher(text);
        assertThat(m.find()).as(text).isTrue();
        MockHttpServletResponse out = call(post("/api/public/" + m.group(1) + "/reminders/opt-out"), null, Map.of("token", m.group(2)));
        assertThat(out.getStatus()).as(out.getContentAsString()).isEqualTo(200);
        assertThat(body(out).get("optedOut").asBoolean()).isTrue();
        startsIn(b, Duration.ofMinutes(100));
        reminders.run();
        assertThat(sent(b, "2h")).isEqualTo(1);
        assertThat(queued(s)).as("só o de 24 h, de antes do descadastro").isEqualTo(1);
        MockHttpServletResponse back = call(post("/api/public/" + m.group(1) + "/reminders/opt-in"), null, Map.of("token", m.group(2)));
        assertThat(back.getStatus()).isEqualTo(200);
        assertThat(body(back).get("optedOut").asBoolean()).isFalse();
        assertThat(ownerCount("SELECT count(*) FROM reminder_opt_outs WHERE tenant_id = ?::uuid", s.tenantId())).isZero();
        startsIn(b, Duration.ofHours(21));   // outro horário: outro lembrete
        reminders.run();
        assertThat(queued(s)).as("desfeito: volta a receber").isEqualTo(2);
    }

    @Test
    @DisplayName("outbox_enqueue: só lembrete, e só um e-mail de texto (to, subject, text) pequeno; o registro antigo sai em 7 dias, com piso")
    void functionGuards() throws Exception {
        Shop s = shop();
        String ok = "{\"to\": \"a@b.c\", \"subject\": \"s\", \"text\": \"t\"}";
        String reminder = Messaging.REMINDER;
        for (String[] bad : new String[][]{
                {"outro.tipo", ok, "tipo de evento não permitido"},
                {null, ok, "tipo de evento não permitido"},
                {Messaging.EMAIL, ok, "tipo de evento não permitido"},
                {reminder, null, "conteúdo do evento inválido"},
                {reminder, "[]", "conteúdo do evento inválido"},
                {reminder, "{\"to\": \"a@b.c\", \"subject\": \"s\"}", "conteúdo do evento inválido"},
                {reminder, "{\"to\": \"a@b.c\", \"subject\": \"s\", \"text\": \"t\", \"bcc\": \"x\"}", "conteúdo do evento inválido"},
                {reminder, "{\"to\": 1, \"subject\": \"s\", \"text\": \"t\"}", "conteúdo do evento inválido"},
                {reminder, "{\"to\": \"a@b.c\", \"subject\": 1, \"text\": \"t\"}", "conteúdo do evento inválido"},
                {reminder, "{\"to\": \"a@b.c\", \"subject\": \"s\", \"text\": 1}", "conteúdo do evento inválido"},
                {reminder, "{\"to\": \"a@b.c\", \"subject\": \"s\", \"text\": \"" + "x".repeat(20000) + "\"}", "conteúdo do evento inválido"},
                {reminder, "{\"to\": \"a@b.c\", \"subject\": \"s\", \"text\": \"t\", \"unsubscribe\": \"javascript:alert(1)\"}", "conteúdo do evento inválido"},
                {reminder, "{\"to\": \"a@b.c\", \"subject\": \"s\", \"text\": \"t\", \"unsubscribe\": 1}", "conteúdo do evento inválido"},
                {reminder, "{\"to\": \"a@b.c\", \"subject\": \"s\", \"text\": \"t\", \"unsubscribe\": null}", "conteúdo do evento inválido"},
                {reminder, "{\"to\": \"a@b.c\", \"subject\": \"s\", \"text\": \"t\", \"unsubscribe\": \"https://a/x\\r\\nBcc: e@x\"}", "conteúdo do evento inválido"},
                {reminder, "{\"to\": \"a@b.c\", \"subject\": \"s\", \"text\": \"t\", \"unsubscribe\": \"https://a/x <y>\"}", "conteúdo do evento inválido"}}) {
            assertThatThrownBy(() -> ownerCount("SELECT count(*) FROM outbox_enqueue(?::uuid, ?::varchar, ?::jsonb, now())",
                    s.tenantId(), bad[0], bad[1])).as(bad[0] + " " + bad[1]).hasMessageContaining(bad[2]);
        }
        assertThat(ownerCount("SELECT count(*) FROM outbox_enqueue(?::uuid, ?::varchar, ?::jsonb, now())", s.tenantId(), reminder, ok))
                .as("sem link de descadastro também vale").isEqualTo(1);
        String to = email();
        UUID event = tx.execute(st -> outbox.reminderFromJob(UUID.fromString(s.tenantId()), to, "Assunto", "Texto",
                "https://agendai.app/agendar/x/lembretes#t"));
        assertThat(ownerCount("SELECT count(*) FROM outbox_events WHERE id = ?::uuid AND tenant_id = ?::uuid AND type = ? AND created_at <= now()",
                String.valueOf(event), s.tenantId(), Messaging.REMINDER)).as("devolve o id do evento gravado").isEqualTo(1);
        assertThat(mail.awaitTextTo(to, "Assunto")).as("pela fila dos lembretes até o e-mail").contains("Texto");
        assertThat(mail.headerTo(to, "Assunto", "List-Unsubscribe")).isEqualTo("<https://agendai.app/agendar/x/lembretes#t>");
        Booked b = book(s, email());
        ownerSql("INSERT INTO reminders_sent (booking_id, kind, starts_at, sent_at) VALUES (?::uuid, '24h', now() - interval '8 days', now())", b.id());
        ownerSql("INSERT INTO reminders_sent (booking_id, kind, starts_at, sent_at) VALUES (?::uuid, '2h', now() - interval '6 days', now())", b.id());
        clock.set(Instant.now());   // o corte da limpeza vem do relógio da aplicação (com piso no banco)
        reminders.run();
        assertThat(sent(b, "24h")).as("8 dias: sai").isZero();
        assertThat(sent(b, "2h")).as("6 dias: fica").isEqualTo(1);
        ownerSql("INSERT INTO reminders_sent (booking_id, kind, starts_at, sent_at) VALUES (?::uuid, '24h', now() - interval '3 days', now())", b.id());
        ownerCount("SELECT reminders_purge('infinity', 10000)");
        assertThat(sent(b, "24h")).as("piso no banco: 3 dias fica, seja qual for o corte pedido").isEqualTo(1);
    }
}

package com.sskings.agendai.auth;

import com.sskings.agendai.support.IntegrationTest;
import com.sskings.agendai.support.MailBox;
import com.sskings.agendai.tenant.ClosedTenantsPurge;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Encerrar o estabelecimento com carência, desistir e o apagamento pelo worker (3.5g2b, V23). */
class BusinessClosureIntegrationTest extends IntegrationTest {

    static final String MONDAY = "2026-11-30";

    @Autowired MailBox mail;
    @Autowired ClosedTenantsPurge purge;

    record Shop(Session ana, String slug, String corte, String joao) {
        String base() {
            return "/api/tenants/" + ana.tenantId();
        }
    }

    Shop shop() throws Exception {
        Session ana = register("Ana Souza", email(), "Barbearia " + UUID.randomUUID().toString().substring(0, 8));
        String slug = body(call(get("/api/me"), ana.token(), null)).get("tenants").get(0).get("slug").asString();
        String base = "/api/tenants/" + ana.tenantId();
        String corte = body(call(post(base + "/services"), ana.token(), Map.of("name", "Corte", "durationMinutes", 30,
                "bufferMinutes", 0, "priceCents", 0, "active", true))).get("id").asString();
        String joao = body(call(post(base + "/professionals"), ana.token(), Map.of("name", "João", "active", true,
                "serviceIds", List.of(corte)))).get("id").asString();
        call(put(base + "/professionals/" + joao + "/working-hours"), ana.token(),
                Map.of("intervals", List.of(Map.of("weekday", 1, "start", "09:00", "end", "12:00"))));
        return new Shop(ana, slug, corte, joao);
    }

    MockHttpServletResponse book(Shop s, String time) throws Exception {
        return call(post(s.base() + "/bookings"), s.ana().token(), Map.of("professionalId", s.joao(), "serviceId", s.corte(),
                "start", MONDAY + "T" + time, "customer", Map.of("name", "Bruno Lima", "phone", "11987654321")));
    }

    MockHttpServletResponse close(Shop s, Session who, String password) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("currentPassword", password);
        return call(post(s.base() + "/closure"), who.token(), body);
    }

    void assertError(MockHttpServletResponse r, int status, String message) throws Exception {
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(status);
        assertThat(body(r).get("message").asString()).isEqualTo(message);
    }

    JsonNode tenantOf(Session who, String tenantId) throws Exception {
        for (JsonNode t : body(call(get("/api/me"), who.token(), null)).get("tenants")) {
            if (t.get("id").asString().equals(tenantId)) return t;
        }
        return null;
    }

    long audited(String tenantId, String action) throws Exception {
        return ownerCount("SELECT count(*) FROM audit_log WHERE tenant_id = ?::uuid AND action = ?", tenantId, action);
    }

    @Test
    @DisplayName("Encerrar: senha errada conta falha; profissional 403; com agendamento por acontecer 409; ok → página fora, painel sem agendamento novo, e-mail a todos os donos")
    void request() throws Exception {
        Shop s = shop();
        Session bia = register("Bia Reis", email(), "Studio " + UUID.randomUUID().toString().substring(0, 6));
        addMember(s.ana().tenantId(), bia.userId(), "OWNER");
        Session pro = register("Paulo", email(), "Loja " + UUID.randomUUID().toString().substring(0, 6));
        addMember(s.ana().tenantId(), pro.userId(), "PROFESSIONAL");

        assertError(close(s, s.ana(), "errada-123"), 400, "Invalid password");
        assertThat(ownerCount("SELECT failed_logins FROM users WHERE id = ?::uuid", s.ana().userId())).as("falha contada").isEqualTo(1);
        assertError(close(s, pro, PASSWORD), 403, "Only owners can do this");
        assertError(close(s, s.ana(), null), 400, "Validation failed");
        assertThat(call(post(s.base() + "/closure"), null, Map.of("currentPassword", PASSWORD)).getStatus()).isEqualTo(401);

        String booking = body(book(s, "09:00")).get("id").asString();
        assertError(close(s, s.ana(), PASSWORD), 409, "Business has upcoming bookings");
        ownerSql("UPDATE bookings SET status = 'PENDING', pending_until = ?, code_hash = 'x', access_hash = md5(id::text) WHERE id = ?::uuid",
                java.sql.Timestamp.from(clock.instant().plusSeconds(600)), booking);
        assertError(close(s, s.ana(), PASSWORD), 409, "Business has upcoming bookings");   // pendente no prazo também
        // o pendente vencido (o job ainda não o expirou) e o que já passou não impedem
        ownerSql("UPDATE bookings SET pending_until = ? WHERE id = ?::uuid", java.sql.Timestamp.from(clock.instant().minusSeconds(1)), booking);
        String past = body(book(s, "11:00")).get("id").asString();
        ownerSql("UPDATE bookings SET starts_at = ?, ends_at = ?, blocked_until = ? WHERE id = ?::uuid",
                java.sql.Timestamp.from(clock.instant().minusSeconds(7200)), java.sql.Timestamp.from(clock.instant().minusSeconds(5400)),
                java.sql.Timestamp.from(clock.instant().minusSeconds(5400)), past);

        MockHttpServletResponse ok = close(s, s.ana(), PASSWORD);
        assertThat(ok.getStatus()).as(ok.getContentAsString()).isEqualTo(200);
        Instant when = Instant.parse(body(ok).get("closingAt").asString());
        assertThat(when).isEqualTo(clock.instant().plus(java.time.Duration.ofDays(30)));
        assertThat(ownerCount("SELECT failed_logins FROM users WHERE id = ?::uuid", s.ana().userId())).as("acerto zera").isZero();
        assertThat(tenantOf(s.ana(), s.ana().tenantId()).get("closingAt").asString()).isEqualTo(when.toString());
        assertThat(tenantOf(pro, s.ana().tenantId()).get("closingAt").isNull()).as("a equipe também vê").isFalse();
        assertThat(audited(s.ana().tenantId(), "tenant.closure_requested")).isEqualTo(1);
        for (Session owner : List.of(s.ana(), bia)) {
            assertThat(mail.awaitTextTo(owner.email(), AccountNotices.CLOSING)).contains("será apagado de vez")
                    .contains(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy").format(when.atZone(java.time.ZoneId.of("America/Sao_Paulo"))));
        }
        assertThat(mail.countTo(pro.email(), AccountNotices.CLOSING)).as("só os donos").isZero();

        assertThat(call(get("/api/public/" + s.slug()), null, null).getStatus()).as("página fora do ar").isEqualTo(404);
        assertError(book(s, "10:00"), 409, "Business is closing");
        assertThat(call(get(s.base() + "/export"), s.ana().token(), null).getStatus()).as("ainda exporta").isEqualTo(200);
        assertError(close(s, s.ana(), PASSWORD), 409, "Business is closing");
    }

    @Test
    @DisplayName("Desistir: a página volta, o painel agenda de novo, e-mail aos donos; repetir não muda nada; só o dono")
    void cancel() throws Exception {
        Shop s = shop();
        Session pro = register("Paulo", email(), "Loja " + UUID.randomUUID().toString().substring(0, 6));
        addMember(s.ana().tenantId(), pro.userId(), "PROFESSIONAL");
        assertThat(close(s, s.ana(), PASSWORD).getStatus()).isEqualTo(200);
        assertError(call(delete(s.base() + "/closure"), pro.token(), null), 403, "Only owners can do this");

        assertThat(call(delete(s.base() + "/closure"), s.ana().token(), null).getStatus()).isEqualTo(204);
        assertThat(tenantOf(s.ana(), s.ana().tenantId()).get("closingAt").isNull()).isTrue();
        assertThat(call(get("/api/public/" + s.slug()), null, null).getStatus()).isEqualTo(200);
        assertThat(book(s, "09:00").getStatus()).isEqualTo(201);
        assertThat(mail.awaitTextTo(s.ana().email(), AccountNotices.CLOSING_CANCELLED)).contains("voltou ao ar");
        assertThat(audited(s.ana().tenantId(), "tenant.closure_cancelled")).isEqualTo(1);

        assertThat(call(delete(s.base() + "/closure"), s.ana().token(), null).getStatus()).as("já aberto").isEqualTo(204);
        assertThat(audited(s.ana().tenantId(), "tenant.closure_cancelled")).isEqualTo(1);
        // nenhum aviso a mais: o pedido seguinte chega, e o "cancelado" continua um só
        call(patch(s.base() + "/bookings/" + body(book(s, "10:00")).get("id").asString()), s.ana().token(), Map.of("status", "CANCELLED"));
        call(patch(s.base() + "/bookings/" + bookingAt(s, "09:00")), s.ana().token(), Map.of("status", "CANCELLED"));
        assertThat(close(s, s.ana(), PASSWORD).getStatus()).isEqualTo(200);
        mail.awaitCountTo(s.ana().email(), AccountNotices.CLOSING, 2);
        Thread.sleep(500);
        assertThat(mail.countTo(s.ana().email(), AccountNotices.CLOSING_CANCELLED)).isEqualTo(1);
    }

    @Test
    @DisplayName("Depois da carência, o worker apaga tudo do estabelecimento, aposenta os links (o atual e os antigos) e deixa só 'tenant.purged'")
    void purge() throws Exception {
        Shop s = shop();
        Shop other = shop();
        String booking = body(book(s, "09:00")).get("id").asString();
        call(patch(s.base() + "/bookings/" + booking), s.ana().token(), Map.of("status", "CANCELLED"));
        var profile = new HashMap<String, Object>(Map.of("name", "Barbearia Nova", "slug", "nova-" + s.slug(), "timeZone", "America/Sao_Paulo"));
        assertThat(call(put(s.base() + "/profile"), s.ana().token(), profile).getStatus()).isEqualTo(200);
        assertThat(close(s, s.ana(), PASSWORD).getStatus()).isEqualTo(200);

        assertThat(purge.run()).as("ainda na carência").isZero();
        ownerSql("UPDATE tenants SET closing_at = ? WHERE id = ?::uuid",   // o relógio dos testes, não o do banco
                java.sql.Timestamp.from(clock.instant().minusSeconds(60)), s.ana().tenantId());
        assertThat(purge.run()).isEqualTo(1);

        assertThat(ownerCount("SELECT count(*) FROM tenants WHERE id = ?::uuid", s.ana().tenantId())).isZero();
        for (String table : List.of("bookings", "customers", "professionals", "services", "memberships", "audit_log", "outbox_events",
                "time_off", "working_hours", "invites", "tenant_slug_aliases", "reminder_links", "reminder_opt_outs")) {
            assertThat(ownerCount(switch (table) {
                case "time_off" -> "SELECT count(*) FROM time_off WHERE tenant_id = ?::uuid";
                case "working_hours" -> "SELECT count(*) FROM working_hours WHERE tenant_id = ?::uuid";
                case "invites" -> "SELECT count(*) FROM invites WHERE tenant_id = ?::uuid";
                case "tenant_slug_aliases" -> "SELECT count(*) FROM tenant_slug_aliases WHERE tenant_id = ?::uuid";
                case "reminder_links" -> "SELECT count(*) FROM reminder_links WHERE tenant_id = ?::uuid";
                case "reminder_opt_outs" -> "SELECT count(*) FROM reminder_opt_outs WHERE tenant_id = ?::uuid";
                case "bookings" -> "SELECT count(*) FROM bookings WHERE tenant_id = ?::uuid";
                case "customers" -> "SELECT count(*) FROM customers WHERE tenant_id = ?::uuid";
                case "professionals" -> "SELECT count(*) FROM professionals WHERE tenant_id = ?::uuid";
                case "services" -> "SELECT count(*) FROM services WHERE tenant_id = ?::uuid";
                case "memberships" -> "SELECT count(*) FROM memberships WHERE tenant_id = ?::uuid";
                case "audit_log" -> "SELECT count(*) FROM audit_log WHERE tenant_id = ?::uuid";
                default -> "SELECT count(*) FROM outbox_events WHERE tenant_id = ?::uuid";
            }, s.ana().tenantId())).as(table).isZero();
        }
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE action = 'tenant.purged' AND target_id = ?::uuid AND tenant_id IS NULL"
                + " AND actor_id = ?::uuid", s.ana().tenantId(), s.ana().userId())).as("com quem pediu").isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM retired_slugs WHERE slug IN (?, ?)", s.slug(), "nova-" + s.slug()))
                .as("o link atual e o antigo").isEqualTo(2);
        assertThat(tenantOf(s.ana(), s.ana().tenantId())).as("a conta fica, sem o estabelecimento").isNull();
        assertThat(call(get("/api/public/" + s.slug()), null, null).getStatus()).isEqualTo(404);
        assertThat(call(get("/api/tenants/" + other.ana().tenantId() + "/profile"), other.ana().token(), null).getStatus())
                .as("o resto fica").isEqualTo(200);

        // o link aposentado não volta: ninguém o toma, nem pelo cadastro
        var taken = new HashMap<String, Object>(Map.of("name", "Outra", "slug", s.slug(), "timeZone", "America/Sao_Paulo"));
        assertError(call(put(other.base() + "/profile"), other.ana().token(), taken), 409, "Link already in use");
        assertThat(purge.run()).as("nada mais a apagar").isZero();
    }

    String bookingAt(Shop s, String time) throws Exception {
        for (JsonNode b : body(call(get(s.base() + "/bookings").param("from", MONDAY).param("to", MONDAY), s.ana().token(), null)).get("bookings")) {
            if (b.get("start").asString().startsWith(MONDAY + "T" + time) && !b.get("status").asString().equals("CANCELLED")) return b.get("id").asString();
        }
        throw new AssertionError("sem agendamento às " + time);
    }

    @Test
    @DisplayName("Agendar enquanto o encerramento está sendo pedido: espera a trava e recebe 409 (nunca entra num estabelecimento encerrando)")
    void bookWhileClosing() throws Exception {
        Shop s = shop();
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var holder = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), "agendai_owner", "owner-test")) {
            holder.setAutoCommit(false);
            try (var st = holder.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                st.setString(1, s.ana().tenantId());
                st.execute();
            }
            try (var st = holder.prepareStatement("UPDATE tenants SET closing_at = now() + interval '30 days' WHERE id = ?::uuid")) {
                st.setString(1, s.ana().tenantId());
                st.executeUpdate();
            }
            var booking = pool.submit(() -> book(s, "09:00"));
            awaitLockWaiter();
            assertThat(booking.isDone()).as("o agendamento espera a trava").isFalse();
            holder.commit();
            assertError(booking.get(30, java.util.concurrent.TimeUnit.SECONDS), 409, "Business is closing");
        } finally {
            pool.shutdown();
        }
    }

    @Test
    @DisplayName("Reservar pela página enquanto o encerramento está sendo pedido: espera a trava e recebe 409")
    void reserveWhileClosing() throws Exception {
        Shop s = shop();
        MockHttpServletResponse hold = call(post("/api/public/" + s.slug() + "/holds"), null, Map.of("serviceId", s.corte(),
                "professionalId", s.joao(), "start", MONDAY + "T10:00"));
        assertThat(hold.getStatus()).as(hold.getContentAsString()).isEqualTo(201);
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var holder = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), "agendai_owner", "owner-test")) {
            holder.setAutoCommit(false);
            try (var st = holder.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                st.setString(1, s.ana().tenantId());
                st.execute();
            }
            try (var st = holder.prepareStatement("UPDATE tenants SET closing_at = now() + interval '30 days' WHERE id = ?::uuid")) {
                st.setString(1, s.ana().tenantId());
                st.executeUpdate();
            }
            var reservation = pool.submit(() -> call(post("/api/public/" + s.slug() + "/bookings"), null, Map.of(
                    "holdToken", body(hold).get("token").asString(),
                    "customer", Map.of("name", "Carla Dias", "phone", "11912345678", "email", "carla@exemplo.com"))));
            awaitLockWaiter();
            assertThat(reservation.isDone()).as("a reserva espera a trava").isFalse();
            holder.commit();
            assertError(reservation.get(30, java.util.concurrent.TimeUnit.SECONDS), 409, "Business is closing");
        } finally {
            pool.shutdown();
        }
    }

    @Test
    @DisplayName("Desistir enquanto o worker espera a trava: o estabelecimento fica")
    void cancelWins() throws Exception {
        Shop s = shop();
        assertThat(close(s, s.ana(), PASSWORD).getStatus()).isEqualTo(200);
        ownerSql("UPDATE tenants SET closing_at = ? WHERE id = ?::uuid",   // o relógio dos testes, não o do banco
                java.sql.Timestamp.from(clock.instant().minusSeconds(60)), s.ana().tenantId());
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var holder = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), "agendai_owner", "owner-test")) {
            holder.setAutoCommit(false);
            try (var st = holder.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                st.setString(1, s.ana().tenantId());
                st.execute();
            }
            var running = pool.submit(() -> purge.run());
            awaitLockWaiter();
            assertThat(running.isDone()).as("o worker espera a trava").isFalse();
            try (var st = holder.prepareStatement("UPDATE tenants SET closing_at = NULL WHERE id = ?::uuid")) {
                st.setString(1, s.ana().tenantId());
                st.executeUpdate();
            }
            holder.commit();
            assertThat(running.get(30, java.util.concurrent.TimeUnit.SECONDS)).isZero();
        } finally {
            pool.shutdown();
        }
        assertThat(ownerCount("SELECT count(*) FROM tenants WHERE id = ?::uuid", s.ana().tenantId())).isEqualTo(1);
    }

    /** Espera até alguma sessão estar parada numa trava (a outra requisição chegou nela), sem depender de um tempo fixo. */
    private void awaitLockWaiter() throws Exception {
        for (int i = 0; i < 200; i++) {
            if (ownerCount("SELECT count(*) FROM pg_locks WHERE NOT granted") > 0) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("ninguém esperou a trava");
    }
}

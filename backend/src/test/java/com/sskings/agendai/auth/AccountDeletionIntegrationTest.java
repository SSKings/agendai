package com.sskings.agendai.auth;

import com.sskings.agendai.support.IntegrationTest;
import com.sskings.agendai.support.MailBox;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Excluir a conta (3.5g2c, V24). */
class AccountDeletionIntegrationTest extends IntegrationTest {

    @Autowired MailBox mail;

    MockHttpServletResponse deleteAccount(Session who, String password) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("currentPassword", password);
        return call(post("/api/me/deletion"), who.token(), body);
    }

    void assertError(MockHttpServletResponse r, int status, String message) throws Exception {
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(status);
        assertThat(body(r).get("message").asString()).isEqualTo(message);
    }

    Session shop(String name) throws Exception {
        return register(name, email(), "Loja " + UUID.randomUUID().toString().substring(0, 8));
    }

    void closing(Session s) throws Exception {
        ownerSql("UPDATE tenants SET closing_at = now() + interval '30 days' WHERE id = ?::uuid", UUID.fromString(s.tenantId()));
    }

    long users(Session s) throws Exception {
        return ownerCount("SELECT count(*) FROM users WHERE id = ?::uuid", s.userId());
    }

    @Test
    @DisplayName("Senha errada conta falha; sem senha 400; sem login 401; única dona de estabelecimento aberto 409")
    void refusals() throws Exception {
        Session ana = shop("Ana Souza");
        assertError(deleteAccount(ana, "errada-123"), 400, "Invalid password");
        assertThat(ownerCount("SELECT failed_logins FROM users WHERE id = ?::uuid", ana.userId())).as("falha contada").isEqualTo(1);
        assertError(deleteAccount(ana, null), 400, "Validation failed");
        assertThat(call(post("/api/me/deletion"), null, Map.of("currentPassword", PASSWORD)).getStatus()).isEqualTo(401);
        assertError(deleteAccount(ana, PASSWORD), 409, "Account is the only owner of a business");
        assertThat(users(ana)).isEqualTo(1);
        assertThat(ownerCount("SELECT failed_logins FROM users WHERE id = ?::uuid", ana.userId())).as("acerto zera").isZero();
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE target_id = ?::uuid AND action = 'account.deleted'", ana.userId()))
                .isZero();
        // o banco também barra (V21/V24), mesmo por fora da aplicação
        assertThatThrownBy(() -> ownerSql("DELETE FROM users WHERE id = ?::uuid", UUID.fromString(ana.userId())))
                .isInstanceOf(SQLException.class).hasMessageContaining("ficaria sem dono");
        closing(ana);   // em encerramento: sair passa (abaixo, em deletes), mas rebaixar o único dono continua barrado
        assertThatThrownBy(() -> ownerSql("UPDATE memberships SET role = 'PROFESSIONAL' WHERE user_id = ?::uuid",
                UUID.fromString(ana.userId()))).isInstanceOf(SQLException.class).hasMessageContaining("ficaria sem dono");
    }

    @Test
    @DisplayName("Com outro dono, como profissional e com o estabelecimento em encerramento: apaga a conta e tudo dela, sai das equipes, avisa por e-mail")
    void deletes() throws Exception {
        Session ana = shop("Ana Souza");
        Session bia = shop("Bia Reis");
        Session caio = shop("Caio Melo");
        addMember(ana.tenantId(), bia.userId(), "OWNER");        // dona com outra dona
        addMember(caio.tenantId(), bia.userId(), "PROFESSIONAL"); // e profissional em outro
        String pro = body(call(post("/api/tenants/" + caio.tenantId() + "/professionals"), caio.token(),
                Map.of("name", "Bia", "active", true, "serviceIds", List.of()))).get("id").asString();
        ownerSql("UPDATE professionals SET user_id = ?::uuid WHERE id = ?::uuid", UUID.fromString(bia.userId()), UUID.fromString(pro));
        closing(bia);                                            // o estabelecimento dela, em encerramento
        String login = refreshCookie(call(post("/api/auth/login"), null, Map.of("email", bia.email(), "password", PASSWORD)));

        MockHttpServletResponse ok = deleteAccount(bia, PASSWORD);
        assertThat(ok.getStatus()).as(ok.getContentAsString()).isEqualTo(204);
        assertThat(ok.getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");

        assertThat(users(bia)).isZero();
        for (String sql : List.of("SELECT count(*) FROM memberships WHERE user_id = ?::uuid",
                "SELECT count(*) FROM refresh_tokens WHERE user_id = ?::uuid",
                "SELECT count(*) FROM account_tokens WHERE user_id = ?::uuid",
                "SELECT count(*) FROM known_devices WHERE user_id = ?::uuid",
                "SELECT count(*) FROM professionals WHERE user_id = ?::uuid",
                "SELECT count(*) FROM audit_log WHERE actor_id = ?::uuid")) {
            assertThat(ownerCount(sql, bia.userId())).as(sql).isZero();
        }
        assertThat(ownerCount("SELECT count(*) FROM professionals WHERE id = ?::uuid", pro)).as("o profissional fica").isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM tenants WHERE id = ?::uuid AND closing_at IS NOT NULL", bia.tenantId()))
                .as("o estabelecimento em encerramento segue até a purga").isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE action = 'account.deleted' AND target_id = ?::uuid"
                + " AND tenant_id IS NULL AND actor_id IS NULL", bia.userId())).isEqualTo(1);
        for (Session t : List.of(ana, caio, bia)) {
            assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE action = 'team.member_left' AND tenant_id = ?::uuid"
                    + " AND target_id = ?::uuid", t.tenantId(), bia.userId())).as("no log de cada equipe").isEqualTo(1);
        }
        assertThat(mail.awaitTextTo(bia.email(), AccountNotices.ACCOUNT_DELETED)).contains("foi excluída");

        assertThat(call(get("/api/me"), bia.token(), null).getStatus()).as("a sessão acabou").isEqualTo(401);
        assertThat(refresh(login).getStatus()).isEqualTo(401);
        assertThat(call(post("/api/auth/login"), null, Map.of("email", bia.email(), "password", PASSWORD)).getStatus())
                .isEqualTo(401);
        assertThat(call(get("/api/me"), ana.token(), null).getStatus()).as("a outra dona segue").isEqualTo(200);
    }

    @Test
    @DisplayName("Conta sem equipe nenhuma (saiu de todas): apaga direto")
    void noTeams() throws Exception {
        Session ana = shop("Ana Souza");
        Session bia = shop("Bia Reis");
        addMember(ana.tenantId(), bia.userId(), "OWNER");
        ownerSql("DELETE FROM tenants WHERE id = ?::uuid", UUID.fromString(bia.tenantId()));
        ownerSql("DELETE FROM memberships WHERE user_id = ?::uuid", UUID.fromString(bia.userId()));
        assertThat(deleteAccount(bia, PASSWORD).getStatus()).isEqualTo(204);
        assertThat(users(bia)).isZero();
    }

    @Test
    @DisplayName("Espera a trava do estabelecimento e decide pelo que ficou: o outro dono saiu enquanto isso → 409, nada gravado")
    void waitsForTheLock() throws Exception {
        Session ana = shop("Ana Souza");
        Session bia = shop("Bia Reis");
        addMember(ana.tenantId(), bia.userId(), "OWNER");
        closing(bia);
        MockHttpServletResponse r = whileHolding(ana.tenantId(), "DELETE FROM memberships WHERE tenant_id = ?::uuid AND user_id = ?::uuid",
                ana.userId(), () -> deleteAccount(bia, PASSWORD));
        assertError(r, 409, "Account is the only owner of a business");
        assertThat(users(bia)).isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE action = 'team.member_left' AND target_id = ?::uuid", bia.userId()))
                .as("o que o laço gravou antes do 409 volta atrás").isZero();
    }

    @Test
    @DisplayName("Tirada da equipe enquanto esperava a trava: segue sem aquele estabelecimento")
    void removedWhileWaiting() throws Exception {
        Session ana = shop("Ana Souza");
        Session bia = shop("Bia Reis");
        addMember(ana.tenantId(), bia.userId(), "PROFESSIONAL");
        closing(bia);
        MockHttpServletResponse r = whileHolding(ana.tenantId(), "DELETE FROM memberships WHERE tenant_id = ?::uuid AND user_id = ?::uuid",
                bia.userId(), () -> deleteAccount(bia, PASSWORD));
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(204);
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE action = 'team.member_left' AND tenant_id = ?::uuid", ana.tenantId()))
                .as("já não era da equipe").isZero();
    }

    /**
     * Segura a trava do estabelecimento numa transação à parte, roda {@code sql} (tenant, user) nela, dispara a
     * requisição, espera ela parar na trava e só então confirma.
     */
    private MockHttpServletResponse whileHolding(String tenantId, String sql, String userId,
                                                 java.util.concurrent.Callable<MockHttpServletResponse> request) throws Exception {
        var pool = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (var holder = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), "agendai_owner", "owner-test")) {
            holder.setAutoCommit(false);
            try (var st = holder.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                st.setString(1, tenantId);
                st.execute();
            }
            try (var st = holder.prepareStatement(sql)) {
                st.setObject(1, UUID.fromString(tenantId));
                st.setObject(2, UUID.fromString(userId));
                st.executeUpdate();
            }
            var pending = pool.submit(request);
            for (int i = 0; ownerCount("SELECT count(*) FROM pg_locks WHERE NOT granted") == 0; i++) {
                assertThat(i).as("a exclusão devia esperar a trava").isLessThan(400);
                Thread.sleep(25);
            }
            assertThat(pending.isDone()).isFalse();
            holder.commit();
            return pending.get(30, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            pool.shutdown();
        }
    }
}

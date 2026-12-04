package com.sskings.agendai.auth;

import com.sskings.agendai.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** A limpeza das contas (3.5h1, V25 accounts_cleanup): apaga só o que passou do prazo; o resto fica. */
class AccountsCleanupIntegrationTest extends IntegrationTest {

    @Autowired AccountsCleanup cleanup;

    UUID loginSession(Session s) throws Exception {
        MockHttpServletResponse r = call(post("/api/auth/login"), null, Map.of("email", s.email(), "password", PASSWORD));
        assertThat(r.getStatus()).isEqualTo(200);
        String token = body(r).get("accessToken").asString();
        for (var one : body(call(get("/api/me/sessions"), token, null))) {
            if (one.get("current").asBoolean()) return UUID.fromString(one.get("id").asString());
        }
        throw new AssertionError("sem a sessão atual");
    }

    String unconfirmed() throws Exception {
        String email = email();
        assertThat(call(post("/api/auth/register"), null, Map.of("name", "Caio Lima", "email", email, "password", PASSWORD,
                "businessName", "Studio do Caio")).getStatus()).isEqualTo(202);
        confirmationToken(email);   // o envio terminou: o link existe
        return email;
    }

    /**
     * SQL do dono com {@code t()} = o relógio da aplicação (o banco conta os prazos por LEAST(relógio, now()); o relógio
     * de teste fica no passado, então os prazos andam a partir dele, não do relógio real).
     */
    void at(String sql, Object... params) throws Exception {
        try (var c = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), "agendai_owner", "owner-test")) {
            try (var st = c.prepareStatement("SELECT set_config('agendai.test_now', ?, false)")) {
                st.setString(1, clock.instant().toString());
                st.execute();
            }
            try (var st = c.prepareStatement(sql.replace("t()", "current_setting('agendai.test_now')::timestamptz"))) {
                for (int i = 0; i < params.length; i++) st.setObject(i + 1, params[i]);
                st.executeUpdate();
            }
        }
    }

    long users(String email) throws Exception {
        return ownerCount("SELECT count(*) FROM users WHERE email = ?", email);
    }

    @Test
    @DisplayName("Apaga tokens e sessões que já acabaram, links vencidos e contas nunca confirmadas; zera bloqueios de login antigos")
    void cleans() throws Exception {
        Session ana = register();
        UUID ended = loginSession(ana);       // encerrada há 8 dias
        UUID drained = loginSession(ana);     // todos os tokens vencidos há 8 dias
        UUID alive = loginSession(ana);       // segue, mas um token velho dela some
        UUID recentlyEnded = loginSession(ana);
        at("UPDATE user_sessions SET created_at = t() - interval '10 days', revoked_at = t() - interval '8 days' WHERE id = ?", ended);
        at("UPDATE user_sessions SET created_at = t() - interval '40 days' WHERE id = ?", drained);
        at("UPDATE refresh_tokens SET created_at = t() - interval '40 days', expires_at = t() - interval '8 days' WHERE family_id = ?", drained);
        at("UPDATE user_sessions SET revoked_at = t() - interval '1 day' WHERE id = ?", recentlyEnded);
        at("INSERT INTO refresh_tokens (id, user_id, family_id, token_hash, created_at, expires_at, used_at) "
                + "VALUES (gen_random_uuid(), ?, ?, md5(random()::text) || md5(random()::text), t() - interval '40 days', t() - interval '8 days', t() - interval '39 days')",
                UUID.fromString(ana.userId()), alive);

        String old = unconfirmed();
        at("UPDATE users SET created_at = t() - interval '8 days' WHERE email = ?", old);
        at("UPDATE account_tokens SET created_at = created_at - interval '3 days', expires_at = expires_at - interval '3 days' "
                + "WHERE user_id = (SELECT id FROM users WHERE email = ?)", old);
        String relinked = unconfirmed();   // antiga, mas com link de confirmação valendo (recadastrou)
        at("UPDATE users SET created_at = t() - interval '8 days' WHERE email = ?", relinked);
        String fresh = unconfirmed();

        Session bia = register("Bia Reis", email(), "Studio da Bia");
        at("UPDATE users SET failed_logins = 3, lock_count = 2, locked_until = t() - interval '31 days' WHERE id = ?::uuid", ana.userId());
        at("UPDATE users SET failed_logins = 1, lock_count = 1, locked_until = t() - interval '1 day' WHERE id = ?::uuid", bia.userId());
        at("INSERT INTO account_tokens (id, user_id, purpose, token_hash, created_at, expires_at) VALUES "
                + "(gen_random_uuid(), ?::uuid, 'PASSWORD_RESET', md5('a') || md5('b'), t() - interval '3 days', t() - interval '3 days' + interval '30 minutes'), "
                + "(gen_random_uuid(), ?::uuid, 'PASSWORD_RESET', md5('c') || md5('d'), t() - interval '1 hour', t() - interval '30 minutes')",
                bia.userId(), bia.userId());

        UUID young = loginSession(ana);   // criada há 2 dias, sem token nenhum (apagados à mão): fica até completar 7
        at("UPDATE user_sessions SET created_at = t() - interval '2 days' WHERE id = ?", young);
        at("DELETE FROM refresh_tokens WHERE family_id = ?", young);

        assertThat(cleanup.run()).isPositive();

        assertThat(ownerCount("SELECT count(*) FROM user_sessions WHERE id IN (?, ?)", ended, drained)).isZero();
        assertThat(ownerCount("SELECT count(*) FROM refresh_tokens WHERE family_id IN (?, ?)", ended, drained)).isZero();
        assertThat(ownerCount("SELECT count(*) FROM user_sessions WHERE id IN (?, ?)", alive, recentlyEnded)).isEqualTo(2);
        assertThat(ownerCount("SELECT count(*) FROM refresh_tokens WHERE family_id = ?", alive)).as("só o token vencido saiu").isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM user_sessions WHERE user_id = ?::uuid AND revoked_at IS NULL", ana.userId()))
                .as("a do cadastro, a viva e a recente sem token").isEqualTo(3);

        assertThat(users(old)).isZero();
        assertThat(users(relinked)).isEqualTo(1);
        assertThat(users(fresh)).isEqualTo(1);

        assertThat(ownerCount("SELECT count(*) FROM account_tokens WHERE user_id = ?::uuid AND purpose = 'PASSWORD_RESET'", bia.userId())).as("o vencido há menos de 1 dia fica").isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM users WHERE id = ?::uuid AND failed_logins = 0 AND lock_count = 0 AND locked_until IS NULL",
                ana.userId())).isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM users WHERE id = ?::uuid AND lock_count = 1", bia.userId())).isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM user_sessions WHERE id = ?", young)).isEqualTo(1);

        assertThat(call(get("/api/me"), ana.token(), null).getStatus()).as("a sessão do cadastro segue").isEqualTo(200);
    }

    @Test
    @DisplayName("Quem chama não adianta o relógio (LEAST com now()) e o lote fica entre 1 e 10000")
    void callerCannotAdvanceClock() throws Exception {
        String email = unconfirmed();
        ownerSql("UPDATE users SET created_at = now() - interval '1 day' WHERE email = ?", email);
        ownerSql("UPDATE account_tokens SET created_at = created_at - interval '3 days', expires_at = expires_at - interval '3 days' "
                + "WHERE user_id = (SELECT id FROM users WHERE email = ?)", email);
        assertThat(ownerCount("SELECT accounts_cleanup(now() + interval '30 days', 5)")).isGreaterThanOrEqualTo(0);
        assertThat(users(email)).as("1 dia no relógio do banco, por mais que peçam 30 adiante").isEqualTo(1);
        for (String max : List.of("0", "-5", "50000")) {
            assertThat(ownerCount("SELECT accounts_cleanup(now(), CAST(? AS integer))", max)).as(max).isBetween(0L, 10000L);
        }
        assertThat(ownerCount("SELECT accounts_cleanup(now(), NULL)")).isBetween(0L, 1L);
    }
}

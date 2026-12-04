package com.sskings.agendai.auth;

import com.sskings.agendai.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Sessões por aparelho (3.5h1, V25): listar, encerrar uma, encerrar as outras, sair só deste aparelho. */
class SessionsIntegrationTest extends IntegrationTest {

    static final String FIREFOX = "Mozilla/5.0 (X11; Linux x86_64; rv:120.0) Gecko/20100101 Firefox/120.0";
    static final String IPHONE = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605 Version/17.0 Mobile/15E148 Safari/604.1";

    record Login(String token, String refresh) {}

    Login login(Session s, String userAgent) throws Exception {
        MockHttpServletResponse r = call(post("/api/auth/login").header(HttpHeaders.USER_AGENT, userAgent), null,
                Map.of("email", s.email(), "password", PASSWORD));
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(200);
        return new Login(body(r).get("accessToken").asString(), refreshCookie(r));
    }

    JsonNode sessions(String token) throws Exception {
        MockHttpServletResponse r = call(get("/api/me/sessions"), token, null);
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(200);
        return body(r);
    }

    String idOf(JsonNode list, String device) {
        for (JsonNode s : list) if (s.get("device").asString().equals(device)) return s.get("id").asString();
        throw new AssertionError("sem sessão " + device + " em " + list);
    }

    @Test
    @DisplayName("Lista os aparelhos (rótulo da lista fechada, a atual marcada, o último uso pela renovação); encerrar um derruba o access e o refresh dele na hora")
    void listAndRevoke() throws Exception {
        Session s = register();
        Login pc = login(s, FIREFOX);
        clock.advance(Duration.ofMinutes(5));
        Login phone = login(s, IPHONE);

        JsonNode list = sessions(pc.token());
        assertThat(list).hasSize(3);   // a do cadastro (confirmação) e as duas
        assertThat(list.get(0).get("device").asString()).as("mais recente primeiro").isEqualTo("Safari no iOS");
        String pcId = idOf(list, "Firefox no Linux");
        for (JsonNode one : list) assertThat(one.get("current").asBoolean()).isEqualTo(one.get("id").asString().equals(pcId));
        assertThat(list.toString()).as("nada do User-Agent cru nem de IP").doesNotContain("Mozilla").doesNotContain("127.0.0");

        clock.advance(Duration.ofMinutes(5));
        MockHttpServletResponse renewed = refresh(pc.refresh());
        assertThat(renewed.getStatus()).isEqualTo(200);
        String pcToken = body(renewed).get("accessToken").asString();
        JsonNode after = sessions(pcToken);
        assertThat(after.get(0).get("id").asString()).as("renovar conta como uso").isEqualTo(pcId);
        assertThat(after.get(0).get("current").asBoolean()).as("o token renovado é da mesma sessão").isTrue();

        String phoneId = idOf(after, "Safari no iOS");
        assertThat(call(delete("/api/me/sessions/" + phoneId), pcToken, null).getStatus()).isEqualTo(204);
        assertThat(call(get("/api/me"), phone.token(), null).getStatus()).as("o access token dele cai na hora").isEqualTo(401);
        assertThat(refresh(phone.refresh()).getStatus()).isEqualTo(401);
        assertThat(call(get("/api/me"), pcToken, null).getStatus()).as("este segue").isEqualTo(200);
        assertThat(sessions(pcToken)).hasSize(2);
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE action = 'account.session_revoked' AND target_id = ?::uuid", phoneId))
                .isEqualTo(1);

        assertThat(call(delete("/api/me/sessions/" + phoneId), pcToken, null).getStatus()).as("já encerrada").isEqualTo(404);
        Session other = register("Bia Reis", email(), "Studio da Bia");
        String othersId = sessions(other.token()).get(0).get("id").asString();
        assertThat(call(delete("/api/me/sessions/" + othersId), pcToken, null).getStatus()).as("de outra conta").isEqualTo(404);
        assertThat(call(get("/api/me"), other.token(), null).getStatus()).isEqualTo(200);
        assertThat(call(delete("/api/me/sessions/" + UUID.randomUUID()), pcToken, null).getStatus()).isEqualTo(404);
        assertThat(call(get("/api/me/sessions"), null, null).getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("Encerrar as outras: só esta segue (auditado uma vez; de novo, nada muda); sair encerra só este aparelho")
    void revokeOthersAndLogout() throws Exception {
        Session s = register();
        Login pc = login(s, FIREFOX);
        Login phone = login(s, IPHONE);
        assertThat(call(delete("/api/me/sessions"), pc.token(), null).getStatus()).isEqualTo(204);
        assertThat(call(get("/api/me"), s.token(), null).getStatus()).isEqualTo(401);
        assertThat(call(get("/api/me"), phone.token(), null).getStatus()).isEqualTo(401);
        assertThat(refresh(s.refresh()).getStatus()).isEqualTo(401);
        assertThat(sessions(pc.token())).hasSize(1);
        assertThat(call(delete("/api/me/sessions"), pc.token(), null).getStatus()).isEqualTo(204);
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE action = 'account.sessions_revoked' AND target_id = ?::uuid", s.userId()))
                .isEqualTo(1);

        Login tablet = login(s, IPHONE);
        MockHttpServletResponse out = call(post("/api/auth/logout"), pc.token(), null);
        assertThat(out.getStatus()).isEqualTo(204);
        assertThat(out.getHeader(HttpHeaders.SET_COOKIE)).contains("Max-Age=0");
        assertThat(call(get("/api/me"), pc.token(), null).getStatus()).isEqualTo(401);
        assertThat(refresh(pc.refresh()).getStatus()).isEqualTo(401);
        assertThat(call(get("/api/me"), tablet.token(), null).getStatus()).as("o outro aparelho segue").isEqualTo(200);
    }

    @Test
    @DisplayName("Sessão encerrada não renova nem com um token ainda não usado; reuso do refresh encerra a sessão")
    void revokedSessionDoesNotRotate() throws Exception {
        Session s = register();
        Login pc = login(s, FIREFOX);
        String pcId = idOf(sessions(pc.token()), "Firefox no Linux");
        ownerSql("UPDATE user_sessions SET revoked_at = now() WHERE id = ?::uuid", UUID.fromString(pcId));
        assertThat(refresh(pc.refresh()).getStatus()).isEqualTo(401);

        Login phone = login(s, IPHONE);
        String phoneId = idOf(sessions(phone.token()), "Safari no iOS");
        assertThat(refresh(phone.refresh()).getStatus()).isEqualTo(200);
        assertThat(refresh(phone.refresh()).getStatus()).as("reuso").isEqualTo(401);
        assertThat(ownerCount("SELECT count(*) FROM user_sessions WHERE id = ?::uuid AND revoked_at IS NOT NULL", phoneId)).isEqualTo(1);
    }

    @Test
    @DisplayName("Trocar a senha deixa só este aparelho, numa sessão nova; encerrar a própria sessão pela lista apaga o cookie")
    void changePasswordLeavesOnlyThis() throws Exception {
        Session s = register();
        Login pc = login(s, FIREFOX);
        login(s, IPHONE);
        MockHttpServletResponse changed = call(put("/api/me/password").header(HttpHeaders.USER_AGENT, FIREFOX), pc.token(),
                Map.of("currentPassword", PASSWORD, "newPassword", "Outra#Senha77"));
        assertThat(changed.getStatus()).as(changed.getContentAsString()).isEqualTo(200);
        String token = body(changed).get("accessToken").asString();
        JsonNode list = sessions(token);
        assertThat(list).hasSize(1);
        assertThat(list.get(0).get("current").asBoolean()).isTrue();
        assertThat(ownerCount("SELECT count(*) FROM user_sessions WHERE user_id = ?::uuid AND revoked_at IS NULL", s.userId())).isEqualTo(1);

        MockHttpServletResponse own = call(delete("/api/me/sessions/" + list.get(0).get("id").asString()), token, null);
        assertThat(own.getStatus()).isEqualTo(204);
        assertThat(own.getHeader(HttpHeaders.SET_COOKIE)).contains("agendai_refresh=;").contains("Max-Age=0");
        assertThat(call(get("/api/me"), token, null).getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("Sessão que já não renova (último uso além da validade do refresh) sai da lista; o reuso guarda a primeira data de encerramento")
    void staleSessionsHidden() throws Exception {
        Session s = register();
        Login pc = login(s, FIREFOX);
        String pcId = idOf(sessions(pc.token()), "Firefox no Linux");
        ownerSql("UPDATE user_sessions SET last_used_at = last_used_at - interval '31 days' WHERE id <> ?::uuid AND user_id = ?::uuid",
                UUID.fromString(pcId), UUID.fromString(s.userId()));
        assertThat(sessions(pc.token())).hasSize(1);

        assertThat(refresh(pc.refresh()).getStatus()).isEqualTo(200);
        ownerSql("UPDATE user_sessions SET revoked_at = '2026-01-01T00:00:00Z' WHERE id = ?::uuid", UUID.fromString(pcId));
        assertThat(refresh(pc.refresh()).getStatus()).as("reuso").isEqualTo(401);
        assertThat(ownerCount("SELECT count(*) FROM user_sessions WHERE id = ?::uuid AND revoked_at = '2026-01-01T00:00:00Z'", pcId)).isEqualTo(1);
    }
}

package com.sskings.agendai.auth;

import com.sskings.agendai.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Nome e e-mail da conta (3.5e1, docs/seguranca.md). */
class AccountChangesIntegrationTest extends IntegrationTest {

    private static final Pattern LINK = Pattern.compile("/confirmar-novo-email#([A-Za-z0-9_-]{43})");

    private MockHttpServletResponse requestChange(Session s, String newEmail, String password) throws Exception {
        return call(post("/api/me/email"), s.token(), Map.of("newEmail", newEmail, "currentPassword", password));
    }

    private MockHttpServletResponse confirmChange(String token) throws Exception {
        return call(post("/api/auth/email/change/confirm"), null, Map.of("token", token));
    }

    private String linkTo(String email, int nth) throws Exception {
        assertThat(mailBox.awaitCountTo(email, EmailChanges.CONFIRM_SUBJECT, nth)).isEqualTo(nth);
        Matcher m = LINK.matcher(mailBox.awaitTextTo(email, EmailChanges.CONFIRM_SUBJECT));
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    private void assertError(MockHttpServletResponse r, int status, String message) throws Exception {
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(status);
        assertThat(body(r).get("message").asString()).isEqualTo(message);
    }

    @Test
    @DisplayName("Exportar a própria conta (3.5g2a): cadastro, estabelecimentos e datas dos aparelhos; nada de senha, hash ou contadores")
    void exportAccount() throws Exception {
        Session ana = register();
        MockHttpServletResponse r = call(get("/api/me/export"), ana.token(), null);
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(200);
        var e = body(r);
        assertThat(e.get("exportedAt").asString()).isNotBlank();
        assertThat(e.get("formatVersion").asInt()).isEqualTo(1);
        assertThat(e.get("account").get("id").asString()).isEqualTo(ana.userId());
        assertThat(e.get("account").get("email").asString()).isEqualTo(ana.email());
        assertThat(e.get("account").get("name").asString()).isEqualTo("Ana Souza");
        assertThat(e.get("account").get("createdAt").asString()).isNotBlank();
        assertThat(e.get("account").get("emailVerifiedAt").asString()).isNotBlank();
        assertThat(e.get("businesses").get(0).get("id").asString()).isEqualTo(ana.tenantId());
        assertThat(e.get("businesses").get(0).get("role").asString()).isEqualTo("OWNER");
        assertThat(e.get("devices")).hasSize(1);
        assertThat(e.get("devices").get(0).get("firstSeen").asString()).isNotBlank();
        assertThat(e.get("devices").get(0).get("lastSeen").asString()).isNotBlank();
        assertThat(e.get("sessions")).as("as sessões (3.5h1)").hasSize(1);
        assertThat(e.get("sessions").get(0).get("device").asString()).isEqualTo("navegador desconhecido no sistema desconhecido");
        assertThat(e.get("sessions").get(0).get("createdAt").asString()).isNotBlank();
        assertThat(e.get("sessions").get(0).get("revokedAt").isNull()).isTrue();
        assertThat(r.getContentAsString()).doesNotContain("password").doesNotContain("Hash").doesNotContain("token")
                .doesNotContain("failed").doesNotContain("$2");
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE action = 'account.exported' AND actor_id = ?::uuid AND target_id = ?::uuid",
                ana.userId(), ana.userId())).isEqualTo(1);
        assertThat(call(get("/api/me/export"), null, null).getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("Nome: troca com as regras do cadastro (sem controle, sem link), aparece no /api/me")
    void changeName() throws Exception {
        Session s = register();
        MockHttpServletResponse r = call(put("/api/me/name"), s.token(), Map.of("name", "  Ana Lima  "));
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(body(r).get("name").asString()).isEqualTo("Ana Lima");
        assertThat(body(call(get("/api/me"), s.token(), null)).get("name").asString()).isEqualTo("Ana Lima");
        assertThat(call(put("/api/me/name"), s.token(), Map.of("name", "Ana golpe.com")).getStatus()).isEqualTo(400);
        assertThat(call(put("/api/me/name"), s.token(), Map.of("name", "Ana\nLima")).getStatus()).isEqualTo(400);
        assertThat(call(put("/api/me/name"), null, Map.of("name", "Ana")).getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("E-mail: exige a senha; o link vai ao endereço novo; o antigo é avisado do pedido e da troca; só depois de confirmar o login muda")
    void changeEmail() throws Exception {
        Session s = register();
        String fresh = email();
        assertError(requestChange(s, fresh, "Errada12345"), 400, "Invalid password");
        assertError(requestChange(s, s.email().toUpperCase(), PASSWORD), 400, EmailChanges.SAME);
        MockHttpServletResponse ok = requestChange(s, " " + fresh.toUpperCase() + " ", PASSWORD);
        assertThat(ok.getStatus()).isEqualTo(202);
        assertThat(ok.getContentAsString()).isEmpty();
        String token = linkTo(fresh, 1);
        assertThat(mailBox.awaitTextTo(s.email(), "Pedido de troca")).contains(fresh.charAt(0) + "***@teste.com").doesNotContain(fresh);
        assertThat(call(post("/api/auth/login"), null, Map.of("email", fresh, "password", PASSWORD)).getStatus())
                .as("antes de confirmar, ainda é o antigo").isEqualTo(401);

        assertThat(confirmChange(token).getStatus()).isEqualTo(204);
        assertThat(mailBox.awaitTextTo(s.email(), "foi trocado")).contains("***@teste.com");
        assertThat(call(post("/api/auth/login"), null, Map.of("email", fresh, "password", PASSWORD)).getStatus()).isEqualTo(200);
        assertThat(call(post("/api/auth/login"), null, Map.of("email", s.email(), "password", PASSWORD)).getStatus()).isEqualTo(401);
        assertThat(body(call(get("/api/me"), s.token(), null)).get("email").asString()).isEqualTo(fresh);
        assertError(confirmChange(token), 400, PasswordReset.INVALID_LINK);
    }

    @Test
    @DisplayName("E-mail novo que já tem conta: a mesma resposta (202); o dono dele recebe um aviso, quem pediu não fica sabendo")
    void emailTaken() throws Exception {
        Session ana = register();
        Session bia = register();
        assertThat(requestChange(ana, bia.email(), PASSWORD).getStatus()).isEqualTo(202);
        assertThat(mailBox.awaitTextTo(bia.email(), "Tentativa de cadastro")).contains("já tem uma conta");
        assertThat(mailBox.countTo(bia.email(), EmailChanges.CONFIRM_SUBJECT)).isZero();
        assertThat(mailBox.countTo(ana.email(), "Pedido de troca")).as("nada de pedido de fato").isZero();
    }

    @Test
    @DisplayName("Link: 24 h, uso único, um pedido novo invalida o anterior; endereço que ganhou conta no meio do caminho não vale; malformado, o mesmo 400")
    void linkRules() throws Exception {
        Session s = register();
        String first = email();
        String second = email();
        requestChange(s, first, PASSWORD);
        String old = linkTo(first, 1);
        requestChange(s, second, PASSWORD);
        String current = linkTo(second, 1);
        assertError(confirmChange(old), 400, PasswordReset.INVALID_LINK);

        register("Outra Pessoa", second, "Ateliê Outro");
        assertError(confirmChange(current), 400, PasswordReset.INVALID_LINK);

        String third = email();
        requestChange(s, third, PASSWORD);
        String late = linkTo(third, 1);
        clock.advance(Duration.ofHours(24).plusSeconds(1));
        assertError(confirmChange(late), 400, PasswordReset.INVALID_LINK);
        assertError(confirmChange("curto"), 400, PasswordReset.INVALID_LINK);
        assertError(confirmChange("A".repeat(43)), 400, PasswordReset.INVALID_LINK);
    }

    @Test
    @DisplayName("Pedido de troca: senha errada conta como falha de login (5 bloqueiam: 429)")
    void failuresCount() throws Exception {
        Session s = register();
        for (int i = 0; i < 5; i++) requestChange(s, email(), "Errada12345");
        assertError(requestChange(s, email(), PASSWORD), 429, AuthService.LOCKED);
    }

    private String resetLink(String email, int nth) throws Exception {
        assertThat(call(post("/api/auth/password/forgot"), null, Map.of("email", email)).getStatus()).isEqualTo(202);
        assertThat(mailBox.awaitCountTo(email, PasswordReset.RESET_SUBJECT, nth)).isEqualTo(nth);
        Matcher m = Pattern.compile("/redefinir-senha#([A-Za-z0-9_-]{43})").matcher(mailBox.awaitTextTo(email, PasswordReset.RESET_SUBJECT));
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    @Test
    @DisplayName("Quem tem o e-mail atual retoma a conta: redefinir a senha, ou trocá-la logado, cancela o pedido de troca de e-mail aberto")
    void passwordChangeCancelsEmailChange() throws Exception {
        Session s = register();
        String attacker = email();
        requestChange(s, attacker, PASSWORD);
        String stolen = linkTo(attacker, 1);
        assertThat(call(post("/api/auth/password/reset"), null, Map.of("token", resetLink(s.email(), 1), "newPassword", "Pirilampo9182"))
                .getStatus()).isEqualTo(204);
        assertError(confirmChange(stolen), 400, PasswordReset.INVALID_LINK);

        Session t = register();
        String other = email();
        requestChange(t, other, PASSWORD);
        String pending = linkTo(other, 1);
        assertThat(call(put("/api/me/password"), t.token(), Map.of("currentPassword", PASSWORD, "newPassword", "Pirilampo9182")).getStatus())
                .isEqualTo(200);
        assertError(confirmChange(pending), 400, PasswordReset.INVALID_LINK);
    }

    @Test
    @DisplayName("Confirmar a troca gasta os links de redefinição mandados ao endereço antigo; links de outra finalidade não servem aqui, nem o desta lá")
    void linksDoNotCross() throws Exception {
        Session s = register();
        String oldReset = resetLink(s.email(), 1);
        String fresh = email();
        requestChange(s, fresh, PASSWORD);
        String change = linkTo(fresh, 1);
        assertError(confirmChange(oldReset), 400, PasswordReset.INVALID_LINK);
        assertError(call(post("/api/auth/password/reset"), null, Map.of("token", change, "newPassword", "Pirilampo9182")), 400, PasswordReset.INVALID_LINK);
        assertError(confirm(change, PASSWORD), 400, PasswordReset.INVALID_LINK);
        assertThat(confirmChange(change).getStatus()).isEqualTo(204);
        assertError(call(post("/api/auth/password/reset"), null, Map.of("token", oldReset, "newPassword", "Pirilampo9182")), 400,
                PasswordReset.INVALID_LINK);
    }

    @Test
    @DisplayName("Pedir a troca exige login; a rota está no limite por IP da autenticação")
    void requiresLoginAndRateLimited() throws Exception {
        assertThat(call(post("/api/me/email"), null, Map.of("newEmail", email(), "currentPassword", PASSWORD)).getStatus()).isEqualTo(401);
        Session s = register();
        String ip = ip();
        int last = 0;
        for (int i = 0; i < 21 && last != 429; i++) {
            last = call(post("/api/me/email"), s.token(), Map.of("newEmail", email(), "currentPassword", "Errada12345"), ip).getStatus();
        }
        assertThat(last).isEqualTo(429);
    }
}

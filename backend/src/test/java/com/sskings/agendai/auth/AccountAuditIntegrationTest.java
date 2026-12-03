package com.sskings.agendai.auth;

import com.sskings.agendai.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** As ações da conta entram no log de auditoria (3.5f): quem, o quê e sobre qual conta — só ids. */
class AccountAuditIntegrationTest extends IntegrationTest {

    private long rows(String userId, String action) throws Exception {
        return ownerCount("SELECT count(*) FROM audit_log WHERE actor_id = ?::uuid AND target_id = ?::uuid AND action = ? AND tenant_id IS NULL",
                userId, userId, action);
    }

    private String token(String email, String subject, String page) throws Exception {
        Matcher m = Pattern.compile(page + "#([A-Za-z0-9_-]{43})").matcher(mailBox.awaitTextTo(email, subject));
        assertThat(m.find()).isTrue();
        return m.group(1);
    }

    @Test
    @DisplayName("Cadastro confirmado, nome, senha trocada, bloqueio, redefinição e troca de e-mail: uma linha cada, com a conta como ator e alvo")
    void accountActions() throws Exception {
        Session s = register();
        assertThat(rows(s.userId(), "account.signup_confirmed")).isEqualTo(1);
        call(put("/api/me/name"), s.token(), Map.of("name", "Ana Lima"));
        assertThat(rows(s.userId(), "account.name_changed")).isEqualTo(1);
        String token = body(call(put("/api/me/password"), s.token(), Map.of("currentPassword", PASSWORD, "newPassword", "Pirilampo9182")))
                .get("accessToken").asString();
        assertThat(rows(s.userId(), "account.password_changed")).isEqualTo(1);
        String fresh = email();
        call(post("/api/me/email"), token, Map.of("newEmail", fresh, "currentPassword", "Pirilampo9182"));
        assertThat(rows(s.userId(), "account.email_change_requested")).isEqualTo(1);
        assertThat(call(post("/api/auth/email/change/confirm"), null,
                Map.of("token", token(fresh, EmailChanges.CONFIRM_SUBJECT, "/confirmar-novo-email"))).getStatus()).isEqualTo(204);
        assertThat(rows(s.userId(), "account.email_changed")).isEqualTo(1);

        for (int i = 0; i < 5; i++) call(post("/api/auth/login"), null, Map.of("email", fresh, "password", "Errada12345"));
        assertThat(rows(s.userId(), "account.locked")).isEqualTo(1);
        call(post("/api/auth/password/forgot"), null, Map.of("email", fresh));
        // o link aberto num navegador logado em outra conta: o ator continua sendo a conta do link
        Session other = register();
        assertThat(call(post("/api/auth/password/reset"), other.token(), Map.of("token",
                token(fresh, PasswordReset.RESET_SUBJECT, "/redefinir-senha"), "newPassword", "Vagalume99881")).getStatus()).isEqualTo(204);
        assertThat(rows(s.userId(), "account.password_reset")).isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE actor_id = ?::uuid AND action = 'account.password_reset'", other.userId()))
                .isZero();
    }
}

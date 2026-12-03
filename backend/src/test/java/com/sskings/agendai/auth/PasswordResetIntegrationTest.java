package com.sskings.agendai.auth;

import com.sskings.agendai.security.PasswordStrength;
import com.sskings.agendai.support.IntegrationTest;
import com.sskings.agendai.support.MailBox;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Recuperação de senha por e-mail, que também desbloqueia a conta (fase 3.5a, docs/seguranca.md). */
class PasswordResetIntegrationTest extends IntegrationTest {

    private static final Pattern LINK = Pattern.compile("(https?://\\S+)/redefinir-senha#([A-Za-z0-9_-]{43})");
    private static final String NEW_PASSWORD = "Pirilampo9182";

    @Autowired MailBox mail;

    private MockHttpServletResponse forgot(String email, String ip) throws Exception {
        return call(post("/api/auth/password/forgot"), null, Map.of("email", email), ip);
    }

    private MockHttpServletResponse reset(String token, String password) throws Exception {
        return call(post("/api/auth/password/reset"), null, Map.of("token", token, "newPassword", password));
    }

    private MockHttpServletResponse login(String email, String password) throws Exception {
        return call(post("/api/auth/login"), null, Map.of("email", email, "password", password));
    }

    /** Pede o link e devolve o token do e-mail que chegou (espera o n-ésimo, já que o envio é depois da resposta). */
    private String requestLink(String email, int nth) throws Exception {
        assertThat(forgot(email, ip()).getStatus()).isEqualTo(202);
        assertThat(mail.awaitCountTo(email, PasswordReset.RESET_SUBJECT, nth)).isEqualTo(nth);
        Matcher m = LINK.matcher(mail.awaitTextTo(email, PasswordReset.RESET_SUBJECT));
        assertThat(m.find()).as("o e-mail leva o link com o token no fragmento").isTrue();
        assertThat(m.group(1)).isEqualTo("http://localhost:5173");
        return m.group(2);
    }

    @Test
    @DisplayName("Fluxo: conta bloqueada pede o link, redefine; sessões antigas caem, o bloqueio some, o aviso chega e o link não vale de novo")
    void fullFlow() throws Exception {
        Session s = register();
        String otherDevice = refreshCookie(login(s.email(), PASSWORD));
        for (int i = 0; i < 5; i++) login(s.email(), "Errada12345");
        assertThat(login(s.email(), PASSWORD).getStatus()).as("bloqueada").isEqualTo(401);

        String token = requestLink(s.email().toUpperCase(), 1);
        assertThat(ownerCount("SELECT count(*) FROM account_tokens t JOIN users u ON u.id = t.user_id WHERE u.email = ? AND t.token_hash = ?",
                s.email(), com.sskings.agendai.common.Tokens.sha256(token))).as("no banco só o hash").isEqualTo(1);

        assertThat(reset(token, NEW_PASSWORD).getStatus()).isEqualTo(204);
        assertThat(call(get("/api/me"), s.token(), null).getStatus()).as("access token antigo").isEqualTo(401);
        assertThat(refresh(s.refresh()).getStatus()).isEqualTo(401);
        assertThat(refresh(otherDevice).getStatus()).as("todos os aparelhos").isEqualTo(401);
        assertThat(login(s.email(), PASSWORD).getStatus()).as("senha antiga").isEqualTo(401);
        assertThat(login(s.email(), NEW_PASSWORD).getStatus()).as("desbloqueada, com a senha nova").isEqualTo(200);
        assertThat(mail.awaitTextTo(s.email(), PasswordReset.DONE_SUBJECT)).contains("http://localhost:5173/esqueci-senha");

        assertError(reset(token, "Vagalume99881"), 400, PasswordReset.INVALID_LINK);
    }

    @Test
    @DisplayName("Mesma resposta (202, corpo vazio) para e-mail com e sem conta; sem conta não sai e-mail")
    void sameResponse() throws Exception {
        Session s = register();
        String ghost = email();
        MockHttpServletResponse unknown = forgot(ghost, ip());
        MockHttpServletResponse known = forgot(s.email(), ip());
        assertThat(unknown.getStatus()).isEqualTo(known.getStatus()).isEqualTo(202);
        assertThat(unknown.getContentAsString()).isEqualTo(known.getContentAsString()).isEmpty();
        assertThat(mail.awaitCountTo(s.email(), PasswordReset.RESET_SUBJECT, 1)).isEqualTo(1);
        assertThat(mail.countTo(ghost, "Agendaí")).isZero();
    }

    @Test
    @DisplayName("Link vence em 30 min; senha fraca não gasta o link; usar um link gasta os outros pedidos abertos")
    void expiryAndConsumption() throws Exception {
        Session s = register();
        String first = requestLink(s.email(), 1);
        String second = requestLink(s.email(), 2);
        assertThat(first).isNotEqualTo(second);
        assertError(reset(second, "senha12345"), 400, PasswordStrength.TOO_COMMON);
        assertError(reset(second, "anasouza2026"), 400, PasswordStrength.PERSONAL);
        assertThat(reset(second, NEW_PASSWORD).getStatus()).as("a senha fraca não gastou o link").isEqualTo(204);
        assertError(reset(first, "Vagalume99881"), 400, PasswordReset.INVALID_LINK);

        Session other = register();
        String late = requestLink(other.email(), 1);
        clock.advance(Duration.ofMinutes(30).plusSeconds(1));
        assertError(reset(late, NEW_PASSWORD), 400, PasswordReset.INVALID_LINK);
        assertThat(login(other.email(), PASSWORD).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Limites: 3 e-mails por hora por destinatário (o 4º pedido responde igual, sem e-mail); 10 pedidos por hora por origem")
    void limits() throws Exception {
        Session s = register();
        for (int i = 0; i < 4; i++) assertThat(forgot(s.email(), ip()).getStatus()).isEqualTo(202);
        assertThat(mail.awaitCountTo(s.email(), PasswordReset.RESET_SUBJECT, 3)).isEqualTo(3);
        clock.advance(Duration.ofHours(1));
        assertThat(forgot(s.email(), ip()).getStatus()).isEqualTo(202);
        assertThat(mail.awaitCountTo(s.email(), PasswordReset.RESET_SUBJECT, 4)).as("na hora seguinte, de novo").isEqualTo(4);
        Thread.sleep(500);
        assertThat(mail.countTo(s.email(), PasswordReset.RESET_SUBJECT)).as("o 4º da primeira hora nunca saiu").isEqualTo(4);

        String ip = ip();
        for (int i = 0; i < AccountEmailLimits.PER_SOURCE_HOUR; i++) assertThat(forgot(email(), ip).getStatus()).isEqualTo(202);
        assertError(forgot(email(), ip), 429, "Too many requests");
    }

    @Test
    @DisplayName("Redefinir zera as falhas e a escada do bloqueio: depois dele, 1 falha não bloqueia e o próximo bloqueio volta a 15 min")
    void resetClearsLockState() throws Exception {
        Session s = register();
        for (int i = 0; i < 5; i++) login(s.email(), "Errada12345");
        clock.advance(Duration.ofMinutes(16));
        for (int i = 0; i < 4; i++) login(s.email(), "Errada12345");
        assertThat(reset(requestLink(s.email(), 1), NEW_PASSWORD).getStatus()).isEqualTo(204);
        assertThat(login(s.email(), "Errada12345").getStatus()).isEqualTo(401);
        assertThat(login(s.email(), "Errada12345").getStatus()).as("as 4 falhas anteriores foram zeradas: 2 não bloqueiam").isEqualTo(401);
        for (int i = 0; i < 3; i++) login(s.email(), "Errada12345");
        assertThat(login(s.email(), NEW_PASSWORD).getStatus()).as("5 falhas depois de redefinir: bloqueada").isEqualTo(401);
        clock.advance(Duration.ofMinutes(15).plusSeconds(1));
        assertThat(login(s.email(), NEW_PASSWORD).getStatus()).as("o 1º bloqueio de novo (15 min), não o 2º (30)").isEqualTo(200);
    }

    @Test
    @DisplayName("O mesmo link usado duas vezes ao mesmo tempo: só um vale, só uma senha entra e só um aviso sai")
    void concurrentUse() throws Exception {
        Session s = register();
        String token = requestLink(s.email(), 1);
        String[] passwords = {"Pirilampo9182", "Vagalume99881"};
        int[] status = new int[2];
        java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int n = i;
            threads[i] = new Thread(() -> {
                try {
                    go.await();
                    status[n] = reset(token, passwords[n]).getStatus();
                } catch (Exception e) {
                    status[n] = -1;
                }
            });
            threads[i].start();
        }
        go.countDown();
        for (Thread t : threads) t.join(10_000);
        assertThat(status).containsExactlyInAnyOrder(204, 400);
        String winner = passwords[status[0] == 204 ? 0 : 1];
        String loser = passwords[status[0] == 204 ? 1 : 0];
        assertThat(login(s.email(), winner).getStatus()).isEqualTo(200);
        assertThat(login(s.email(), loser).getStatus()).isEqualTo(401);
        assertThat(mail.awaitCountTo(s.email(), PasswordReset.DONE_SUBJECT, 1)).isEqualTo(1);
        Thread.sleep(300);
        assertThat(mail.countTo(s.email(), PasswordReset.DONE_SUBJECT)).isEqualTo(1);
    }

    @Test
    @DisplayName("Trocar a senha logado gasta os links de redefinição abertos")
    void changePasswordConsumesLinks() throws Exception {
        Session s = register();
        String token = requestLink(s.email(), 1);
        assertThat(call(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/me/password"), s.token(),
                Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD)).getStatus()).isEqualTo(200);
        assertError(reset(token, "Vagalume99881"), 400, PasswordReset.INVALID_LINK);
    }

    @Test
    @DisplayName("Conta ainda não confirmada: redefinir pelo link também confirma (o link prova o e-mail), mas descarta o negócio pendente (pode ser de outra pessoa); ela cria o seu depois, uma vez só")
    void resetConfirmsPendingSignup() throws Exception {
        String email = email();
        call(post("/api/auth/register"), null, Map.of("name", "Ana Souza", "email", email, "password", PASSWORD, "businessName", "Nome de Outra Pessoa"));
        String pendingLink = confirmationToken(email);
        assertThat(reset(requestLink(email, 1), NEW_PASSWORD).getStatus()).isEqualTo(204);
        MockHttpServletResponse in = login(email, NEW_PASSWORD);
        assertThat(in.getStatus()).isEqualTo(200);
        String token = body(in).get("accessToken").asString();
        assertThat(body(call(get("/api/me"), token, null)).get("tenants")).as("nenhum estabelecimento com o nome pendente").isEmpty();
        assertError(confirm(pendingLink, NEW_PASSWORD), 400, PasswordReset.INVALID_LINK);

        MockHttpServletResponse created = call(post("/api/tenants"), token, Map.of("businessName", "Ateliê da Ana"));
        assertThat(created.getStatus()).as(created.getContentAsString()).isEqualTo(201);
        assertThat(body(created).get("slug").asString()).startsWith("atelie-da-ana");
        assertThat(body(created).get("role").asString()).isEqualTo("OWNER");
        assertError(call(post("/api/tenants"), token, Map.of("businessName", "Segundo")), 409, "Already owns a business");
        assertThat(call(post("/api/tenants"), token, Map.of("businessName", "Bar\u0000ra")).getStatus()).isEqualTo(400);
        var link = call(post("/api/tenants"), token, Map.of("businessName", "loja.app"));
        assertThat(link.getStatus()).as("sem link").isEqualTo(400);
        assertThat(body(link).get("errors").get(0).asString()).isEqualTo("businessName: must not contain links or email addresses");
        assertThat(call(post("/api/tenants"), null, Map.of("businessName", "Sem login")).getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("Um link de uma finalidade não serve para outra: confirmação não redefine senha e redefinição não confirma cadastro")
    void purposesDoNotMix() throws Exception {
        String email = email();
        call(post("/api/auth/register"), null, Map.of("name", "Ana Souza", "email", email, "password", PASSWORD, "businessName", "Ateliê"));
        String confirmLink = confirmationToken(email);
        String resetLink = requestLink(email, 1);
        assertError(reset(confirmLink, NEW_PASSWORD), 400, PasswordReset.INVALID_LINK);
        assertError(confirm(resetLink, PASSWORD), 400, PasswordReset.INVALID_LINK);
        assertThat(confirm(confirmLink, PASSWORD).getStatus()).as("os dois continuam valendo para o que são").isEqualTo(200);
        assertThat(reset(resetLink, NEW_PASSWORD).getStatus()).isEqualTo(204);
    }

    @Test
    @DisplayName("Validação: link malformado ou inexistente, e-mail inválido, senha fora da política e campo extra")
    void validation() throws Exception {
        assertError(reset("curto", NEW_PASSWORD), 400, PasswordReset.INVALID_LINK);
        assertError(reset("A".repeat(43), NEW_PASSWORD), 400, PasswordReset.INVALID_LINK);
        assertThat(reset("A".repeat(43), "semnumero").getStatus()).isEqualTo(400);
        assertThat(forgot("nao-e-email", ip()).getStatus()).isEqualTo(400);
        assertThat(forgot("ána@x.com", ip()).getStatus()).isEqualTo(400);
        assertThat(call(post("/api/auth/password/forgot"), null, Map.of("email", email(), "role", "OWNER")).getStatus()).isEqualTo(400);
    }

    private void assertError(MockHttpServletResponse r, int status, String message) throws Exception {
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(status);
        assertThat(body(r).get("message").asString()).isEqualTo(message);
    }
}

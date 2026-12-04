package com.sskings.agendai.auth;

import com.sskings.agendai.security.PasswordStrength;
import com.sskings.agendai.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Cadastro, login, sessão com refresh rotativo, logout e troca de senha (docs/seguranca.md, ADR-005). */
class AuthIntegrationTest extends IntegrationTest {

    private Map<String, Object> registerBody(String email, String password) {
        return new HashMap<>(Map.of("name", "Ana Souza", "email", email, "password", password, "businessName", "Salão da Ana"));
    }

    private MockHttpServletResponse login(String email, String password, String ip) throws Exception {
        return call(post("/api/auth/login"), null, Map.of("email", email, "password", password), ip);
    }

    @Test
    @DisplayName("Cadastro: 202 sem corpo; a conta só entra depois de confirmada (link + senha), que cria o estabelecimento e já devolve a sessão")
    void registerCreatesOwnerAndTenant() throws Exception {
        String email = email();
        MockHttpServletResponse r = call(post("/api/auth/register"), null, registerBody("  " + email.toUpperCase() + " ", PASSWORD));
        assertThat(r.getStatus()).isEqualTo(202);
        assertThat(r.getContentAsString()).isEmpty();
        assertThat(r.getHeader(HttpHeaders.SET_COOKIE)).as("nenhuma sessão antes de confirmar").isNull();
        String token = confirmationToken(email);
        assertError(login(email, PASSWORD, ip()), 401, AuthService.INVALID_LOGIN);
        assertThat(ownerCount("SELECT count(*) FROM memberships m JOIN users u ON u.id = m.user_id WHERE u.email = ?", email))
                .as("sem estabelecimento antes de confirmar").isZero();

        assertError(confirm(token, "Errada12345"), 400, AuthService.SIGNUP_PASSWORD);
        MockHttpServletResponse ok = confirm(token, PASSWORD);
        assertThat(ok.getStatus()).isEqualTo(200);
        JsonNode b = body(ok);
        assertThat(b.get("accessToken").asString()).isNotBlank();
        assertThat(b.get("user").get("email").asString()).isEqualTo(email);
        assertThat(b.has("refreshToken")).as("o refresh nunca vai no corpo").isFalse();
        String cookie = ok.getHeader(HttpHeaders.SET_COOKIE);
        assertThat(cookie).contains("agendai_refresh=").contains("HttpOnly").contains("Secure").contains("SameSite=Strict")
                .contains("Path=/api/auth").contains("Max-Age=2592000");
        assertError(confirm(token, PASSWORD), 400, AuthService.INVALID_LINK);

        JsonNode me = body(call(get("/api/me"), b.get("accessToken").asString(), null));
        assertThat(me.get("tenants")).hasSize(1);
        assertThat(me.get("tenants").get(0).get("name").asString()).isEqualTo("Salão da Ana");
        assertThat(me.get("tenants").get(0).get("slug").asString()).startsWith("salao-da-ana");
        assertThat(me.get("tenants").get(0).get("role").asString()).isEqualTo("OWNER");
        assertThat(me.get("tenants").get(0).get("timeZone").asString()).isEqualTo("America/Sao_Paulo");
        assertThat(login(email, PASSWORD, ip()).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Cadastro com e-mail que já tem conta: a mesma resposta; nada muda na conta e o dono recebe um aviso")
    void registerExistingEmail() throws Exception {
        Session s = register();
        MockHttpServletResponse dup = call(post("/api/auth/register"), null, registerBody(s.email(), "Pirilampo9182"));
        assertThat(dup.getStatus()).isEqualTo(202);
        assertThat(dup.getContentAsString()).isEmpty();
        assertThat(mailBox.awaitTextTo(s.email(), "Tentativa de cadastro")).contains("http://localhost:5173/esqueci-senha");
        assertThat(mailBox.countTo(s.email(), "Confirme seu cadastro")).as("só o do cadastro original").isEqualTo(1);
        assertThat(login(s.email(), PASSWORD, ip()).getStatus()).as("senha de antes").isEqualTo(200);
        assertThat(call(get("/api/me"), s.token(), null).getStatus()).as("sessão de antes continua").isEqualTo(200);
    }

    @Test
    @DisplayName("Cadastro repetido antes de confirmar: os dados novos valem, o link antigo não; o link não ativa sem a senha do cadastro")
    void registerAgainBeforeConfirming() throws Exception {
        String email = email();
        call(post("/api/auth/register"), null, registerBody(email, PASSWORD));
        String first = confirmationToken(email);
        Map<String, Object> again = registerBody(email, "Pirilampo9182");
        again.put("businessName", "Estúdio Novo");
        again.put("name", "Bia Lima");
        assertThat(call(post("/api/auth/register"), null, again).getStatus()).isEqualTo(202);
        assertThat(mailBox.awaitCountTo(email, "Confirme seu cadastro", 2)).isEqualTo(2);
        String second = confirmationToken(email);
        assertThat(second).isNotEqualTo(first);
        assertError(confirm(first, "Pirilampo9182"), 400, AuthService.INVALID_LINK);
        assertError(confirm(second, PASSWORD), 400, AuthService.SIGNUP_PASSWORD);
        MockHttpServletResponse ok = confirm(second, "Pirilampo9182");
        assertThat(ok.getStatus()).isEqualTo(200);
        JsonNode me = body(call(get("/api/me"), body(ok).get("accessToken").asString(), null));
        assertThat(me.get("tenants").get(0).get("name").asString()).isEqualTo("Estúdio Novo");
        assertThat(me.get("name").asString()).isEqualTo("Bia Lima");
    }

    @Test
    @DisplayName("Link de confirmação vence em 24 h; o mesmo limite por destino do 'esqueci a senha' (3/h), com orçamento próprio")
    void confirmationExpiryAndLimits() throws Exception {
        String email = email();
        call(post("/api/auth/register"), null, registerBody(email, PASSWORD));
        String token = confirmationToken(email);
        clock.advance(Duration.ofHours(24).plusSeconds(1));
        assertError(confirm(token, PASSWORD), 400, AuthService.INVALID_LINK);
        assertError(confirm("curto", PASSWORD), 400, AuthService.INVALID_LINK);
        assertError(confirm("A".repeat(43), PASSWORD), 400, AuthService.INVALID_LINK);

        clock.advance(Duration.ofHours(1));
        for (int i = 0; i < 4; i++) assertThat(call(post("/api/auth/register"), null, registerBody(email, PASSWORD)).getStatus()).isEqualTo(202);
        assertThat(mailBox.awaitCountTo(email, "Confirme seu cadastro", 4)).as("1 de antes + 3 desta hora").isEqualTo(4);
        Thread.sleep(500);
        assertThat(mailBox.countTo(email, "Confirme seu cadastro")).isEqualTo(4);
        assertThat(call(post("/api/auth/password/forgot"), null, Map.of("email", email)).getStatus())
                .as("o cadastro não gasta o 'esqueci a senha'").isEqualTo(202);
        assertThat(mailBox.awaitCountTo(email, "Redefinir sua senha", 1)).isEqualTo(1);
    }

    @Test
    @DisplayName("Link público único entre estabelecimentos: o segundo com o mesmo nome ganha -2, o terceiro -3")
    void uniqueSlug() throws Exception {
        String name = "Estúdio Único " + java.util.UUID.randomUUID().toString().substring(0, 6);
        String[] slugs = new String[3];
        for (int i = 0; i < 3; i++) {
            Session s = register("Dono " + i, email(), name);
            slugs[i] = body(call(get("/api/me"), s.token(), null)).get("tenants").get(0).get("slug").asString();
        }
        assertThat(slugs[1]).isEqualTo(slugs[0] + "-2");
        assertThat(slugs[2]).isEqualTo(slugs[0] + "-3");
    }

    @Test
    @DisplayName("Cadastro recusa senha fraca (comum, disfarçada ou com o nome do app) e campo extra")
    void registerValidation() throws Exception {
        for (String weak : new String[]{"password1", "99s3nh499"}) {
            assertError(call(post("/api/auth/register"), null, registerBody(email(), weak)), 400, PasswordStrength.TOO_COMMON);
        }
        for (String personal : new String[]{"Agendai2026x", "anasouza2026"}) {
            assertError(call(post("/api/auth/register"), null, registerBody(email(), personal)), 400, PasswordStrength.PERSONAL);
        }
        Map<String, Object> extra = registerBody(email(), PASSWORD);
        extra.put("role", "OWNER");
        assertError(call(post("/api/auth/register"), null, extra), 400, "Malformed JSON request");
        Map<String, Object> noEmail = registerBody(email(), PASSWORD);
        noEmail.remove("email");
        MockHttpServletResponse missing = call(post("/api/auth/register"), null, noEmail);
        assertThat(missing.getStatus()).isEqualTo(400);
        assertThat(body(missing).get("message").asString()).as("campo faltando é validação, não JSON quebrado").isEqualTo("Validation failed");
        for (String bad : new String[]{"Ana\nINFO falso no log", "Bar\u0000bearia", "Ana\u2028Souza"}) {
            Map<String, Object> control = registerBody(email(), PASSWORD);
            control.put("businessName", bad);
            MockHttpServletResponse r = call(post("/api/auth/register"), null, control);
            assertThat(r.getStatus()).as("caractere de controle").isEqualTo(400);
            assertThat(body(r).get("errors").get(0).asString()).isEqualTo("businessName: must not contain control characters");
        }
        for (String field : new String[]{"name", "businessName"}) {
            Map<String, Object> link = registerBody(email(), PASSWORD);
            link.put(field, "Promoção em https://golpe");
            MockHttpServletResponse r = call(post("/api/auth/register"), null, link);
            assertThat(r.getStatus()).as("link no " + field).isEqualTo(400);
            assertThat(body(r).get("errors").get(0).asString()).isEqualTo(field + ": must not contain links or email addresses");
        }
        Map<String, Object> tooLong = registerBody(email(), PASSWORD);
        tooLong.put("businessName", "x".repeat(101));
        MockHttpServletResponse longer = call(post("/api/auth/register"), null, tooLong);
        assertError(longer, 400, "Validation failed");
        assertThat(body(longer).get("errors").get(0).asString()).startsWith("businessName: ");
    }

    @Test
    @DisplayName("Cadastro só de profissional (3.5g3): sem nome do negócio (ausente ou em branco), a confirmação ativa a conta sem estabelecimento; o convite a põe na equipe")
    void registerWithoutBusiness() throws Exception {
        for (String business : new String[]{null, "   "}) {
            String email = email();
            Map<String, Object> req = registerBody(email, PASSWORD);
            if (business == null) req.remove("businessName"); else req.put("businessName", business);
            assertThat(call(post("/api/auth/register"), null, req).getStatus()).isEqualTo(202);
            String text = mailBox.awaitTextTo(email, "Confirme seu cadastro");
            assertThat(text).contains("ativar a conta no Agendaí.").doesNotContain("criar o seu estabelecimento");
            assertThat(ownerCount("SELECT count(*) FROM users WHERE email = ? AND pending_business_name IS NULL", email)).isEqualTo(1);
            MockHttpServletResponse ok = confirm(confirmationToken(email), PASSWORD);
            assertThat(ok.getStatus()).as(ok.getContentAsString()).isEqualTo(200);
            String token = body(ok).get("accessToken").asString();
            assertThat(body(call(get("/api/me"), token, null)).get("tenants")).as("nenhum estabelecimento").isEmpty();
        }
        // recadastro antes de confirmar sem o negócio: o pendente (que outra pessoa pode ter digitado) some
        String again = email();
        call(post("/api/auth/register"), null, registerBody(again, PASSWORD));
        confirmationToken(again);
        Map<String, Object> without = registerBody(again, PASSWORD);
        without.remove("businessName");
        call(post("/api/auth/register"), null, without);
        mailBox.awaitCountTo(again, "Confirme seu cadastro", 2);
        assertThat(ownerCount("SELECT count(*) FROM users WHERE email = ? AND pending_business_name IS NULL", again))
                .as("registerAgainWithoutBusiness").isEqualTo(1);
        MockHttpServletResponse confirmed = confirm(confirmationToken(again), PASSWORD);
        assertThat(body(call(get("/api/me"), body(confirmed).get("accessToken").asString(), null)).get("tenants")).isEmpty();
        // com o nome, o e-mail fala do estabelecimento (o caso de sempre)
        String owner = email();
        call(post("/api/auth/register"), null, registerBody(owner, PASSWORD));
        assertThat(mailBox.awaitTextTo(owner, "Confirme seu cadastro")).contains("e criar o seu estabelecimento");
    }

    @Test
    @DisplayName("Login: mesma resposta para senha errada e e-mail inexistente; certo devolve token e cookie")
    void login() throws Exception {
        Session s = register();
        MockHttpServletResponse wrong = login(s.email(), "Errada12345", ip());
        MockHttpServletResponse ghost = login(email(), "Errada12345", ip());
        assertThat(wrong.getStatus()).isEqualTo(401);
        assertThat(wrong.getContentAsString()).isEqualTo(ghost.getContentAsString());
        MockHttpServletResponse ok = login(s.email().toUpperCase(), PASSWORD, ip());
        assertThat(ok.getStatus()).isEqualTo(200);
        assertThat(refreshCookie(ok)).isNotBlank();
        assertThat(call(get("/api/me"), body(ok).get("accessToken").asString(), null).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Login sem oráculo: e-mail inexistente, senha errada, conta bloqueada (mesmo com a senha certa) e conta não confirmada respondem igual")
    void loginSameResponse() throws Exception {
        Session locked = register();
        for (int i = 0; i < 5; i++) login(locked.email(), "Errada12345", ip());
        String pending = email();
        call(post("/api/auth/register"), null, registerBody(pending, PASSWORD));
        confirmationToken(pending);
        String ghost = login(email(), PASSWORD, ip()).getContentAsString();
        for (MockHttpServletResponse r : new MockHttpServletResponse[]{login(locked.email(), PASSWORD, ip()),
                login(pending, PASSWORD, ip()), login(locked.email(), "Errada12345", ip())}) {
            assertThat(r.getStatus()).isEqualTo(401);
            assertThat(r.getContentAsString()).isEqualTo(ghost);
        }
        assertThat(ownerCount("SELECT failed_logins FROM users WHERE email = ?", pending)).as("conta não confirmada com a senha certa: não é falha").isZero();
    }

    @Test
    @DisplayName("Bloqueio progressivo: 5 falhas → 15 min (nem a senha certa entra); o 2º bloqueio seguido dura 30 min; acertar zera")
    void lockout() throws Exception {
        Session s = register();
        for (int i = 0; i < 5; i++) assertThat(login(s.email(), "Errada12345", ip()).getStatus()).isEqualTo(401);
        assertError(login(s.email(), PASSWORD, ip()), 401, AuthService.INVALID_LOGIN);
        clock.advance(Duration.ofMinutes(16));
        for (int i = 0; i < 5; i++) login(s.email(), "Errada12345", ip());
        clock.advance(Duration.ofMinutes(16));
        assertThat(login(s.email(), PASSWORD, ip()).getStatus()).as("2º bloqueio: 30 min").isEqualTo(401);
        clock.advance(Duration.ofMinutes(15));
        assertThat(login(s.email(), PASSWORD, ip()).getStatus()).isEqualTo(200);
        for (int i = 0; i < 4; i++) login(s.email(), "Errada12345", ip());
        assertThat(login(s.email(), PASSWORD, ip()).getStatus()).isEqualTo(200);
        for (int i = 0; i < 4; i++) login(s.email(), "Errada12345", ip());
        assertThat(login(s.email(), PASSWORD, ip()).getStatus()).as("acerto zerou as falhas (4 + 4 não bloqueia)").isEqualTo(200);
        for (int i = 0; i < 5; i++) login(s.email(), "Errada12345", ip());
        clock.advance(Duration.ofMinutes(16));
        login(s.email(), "Errada12345", ip());
        assertThat(login(s.email(), PASSWORD, ip()).getStatus())
                .as("acerto zerou a escada (bloqueio de novo em 15 min) e o bloqueio vencido recomeça a contagem de falhas")
                .isEqualTo(200);
    }

    @Test
    @DisplayName("Bloqueio nunca passa de 24 h, mesmo depois de muitos bloqueios seguidos")
    void lockoutCap() throws Exception {
        Session s = register();
        // 7 bloqueios (15 min, 30 min, ... 16 h), cada um esperado até o fim
        for (int round = 0; round < 7; round++) {
            for (int i = 0; i < 5; i++) login(s.email(), "Errada12345", ip());
            clock.advance(Duration.ofHours(24).plusMinutes(1));
        }
        // o 8º dobraria para 32 h: fica em 24 h
        for (int i = 0; i < 5; i++) login(s.email(), "Errada12345", ip());
        clock.advance(Duration.ofHours(23).plusMinutes(59));
        assertError(login(s.email(), PASSWORD, ip()), 401, AuthService.INVALID_LOGIN);   // ainda bloqueado antes de 24 h
        clock.advance(Duration.ofMinutes(2));
        assertThat(login(s.email(), PASSWORD, ip()).getStatus()).as("liberado depois de 24 h").isEqualTo(200);
    }

    @Test
    @DisplayName("Refresh: troca o token (o novo funciona, o cookie muda) e exige o cabeçalho próprio")
    void refreshRotates() throws Exception {
        Session s = register();
        MockHttpServletResponse noHeader = call(post("/api/auth/refresh")
                .cookie(new jakarta.servlet.http.Cookie("agendai_refresh", s.refresh())), null, null);
        assertThat(noHeader.getStatus()).isEqualTo(403);
        MockHttpServletResponse r = refresh(s.refresh());
        assertThat(r.getStatus()).isEqualTo(200);
        String next = refreshCookie(r);
        assertThat(next).isNotBlank().isNotEqualTo(s.refresh());
        assertThat(call(get("/api/me"), body(r).get("accessToken").asString(), null).getStatus()).isEqualTo(200);
        assertThat(refresh(next).getStatus()).isEqualTo(200);
        assertThat(refresh(null).getStatus()).isEqualTo(401);
        assertThat(refresh("nao-e-um-token").getStatus()).isEqualTo(401);
        assertThat(refresh("A".repeat(43)).getStatus()).as("bem formado, mas inexistente").isEqualTo(401);
    }

    @Test
    @DisplayName("Reuso de refresh já trocado (roubo): 401 e a família inteira é revogada — nem o token novo vale mais")
    void refreshReuseRevokesFamily() throws Exception {
        Session s = register();
        String stolen = s.refresh();
        String legit = refreshCookie(refresh(stolen));
        assertThat(refresh(stolen).getStatus()).isEqualTo(401);
        assertThat(refresh(legit).getStatus()).as("família revogada").isEqualTo(401);
        MockHttpServletResponse other = login(s.email(), PASSWORD, ip());
        assertThat(refresh(refreshCookie(other)).getStatus()).as("outro login (outra família) continua").isEqualTo(200);
    }

    @Test
    @DisplayName("Access token vence em 15 min; refresh vence em 30 dias")
    void expiry() throws Exception {
        Session s = register();
        clock.advance(Duration.ofMinutes(16));
        assertThat(call(get("/api/me"), s.token(), null).getStatus()).isEqualTo(401);
        MockHttpServletResponse renewed = refresh(s.refresh());
        assertThat(renewed.getStatus()).isEqualTo(200);
        // o banco guarda microssegundos (arredonda os nanos do relógio): as fronteiras são testadas com folga
        clock.advance(Duration.ofDays(30).minusMinutes(1));
        MockHttpServletResponse stillValid = refresh(refreshCookie(renewed));
        assertThat(stillValid.getStatus()).as("um minuto antes de vencer").isEqualTo(200);
        clock.advance(Duration.ofDays(30).plusSeconds(1));
        assertThat(refresh(refreshCookie(stillValid)).getStatus()).as("um segundo depois de vencer").isEqualTo(401);
    }

    @Test
    @DisplayName("Logout (3.5h1) encerra a sessão deste aparelho: access token, refresh e cookie; o outro aparelho segue")
    void logout() throws Exception {
        Session s = register();
        String otherDevice = refreshCookie(login(s.email(), PASSWORD, ip()));
        MockHttpServletResponse r = call(post("/api/auth/logout"), s.token(), null);
        assertThat(r.getStatus()).isEqualTo(204);
        assertThat(r.getHeader(HttpHeaders.SET_COOKIE)).contains("agendai_refresh=;").contains("Max-Age=0");
        assertThat(call(get("/api/me"), s.token(), null).getStatus()).isEqualTo(401);
        assertThat(refresh(s.refresh()).getStatus()).isEqualTo(401);
        assertThat(refresh(otherDevice).getStatus()).as("o outro aparelho segue logado").isEqualTo(200);
        assertThat(call(post("/api/auth/logout"), null, null).getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("Troca de senha: exige a atual, recusa igual e fraca; revoga as sessões antigas e devolve uma nova")
    void changePassword() throws Exception {
        Session s = register();
        assertError(call(put("/api/me/password"), s.token(), Map.of("currentPassword", "Errada12345", "newPassword", "Pirilampo9182")),
                400, "Invalid password");
        assertError(call(put("/api/me/password"), s.token(), Map.of("currentPassword", PASSWORD, "newPassword", PASSWORD)),
                400, "New password must be different from the current one");
        assertError(call(put("/api/me/password"), s.token(), Map.of("currentPassword", PASSWORD, "newPassword", "senha12345")),
                400, PasswordStrength.TOO_COMMON);
        MockHttpServletResponse ok = call(put("/api/me/password"), s.token(), Map.of("currentPassword", PASSWORD, "newPassword", "Pirilampo9182"));
        assertThat(ok.getStatus()).isEqualTo(200);
        assertThat(call(get("/api/me"), s.token(), null).getStatus()).isEqualTo(401);
        assertThat(refresh(s.refresh()).getStatus()).isEqualTo(401);
        assertThat(call(get("/api/me"), body(ok).get("accessToken").asString(), null).getStatus()).isEqualTo(200);
        assertThat(refresh(refreshCookie(ok)).getStatus()).isEqualTo(200);
        assertThat(login(s.email(), "Pirilampo9182", ip()).getStatus()).isEqualTo(200);
    }

    private void assertError(MockHttpServletResponse r, int status, String message) throws Exception {
        assertThat(r.getStatus()).isEqualTo(status);
        assertThat(body(r).get("message").asString()).isEqualTo(message);
    }

    private MockHttpServletResponse loginOn(String device, String email, String password) throws Exception {
        var req = post("/api/auth/login").header(HttpHeaders.USER_AGENT,
                "Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 Chrome/131.0 Safari/537.36 <script>visite golpe.com</script>");
        if (device != null) req.cookie(new jakarta.servlet.http.Cookie(Devices.COOKIE, device));
        return call(req, null, Map.of("email", email, "password", password), "203.0.113.77");
    }

    private static String deviceCookie(MockHttpServletResponse r) {
        for (String h : r.getHeaders(HttpHeaders.SET_COOKIE)) {
            if (h.startsWith(Devices.COOKIE + "=")) return h;
        }
        return null;
    }

    @Test
    @DisplayName("Aparelho novo (3.5d): o cookie do aparelho é seguro e longo; o mesmo aparelho não avisa; outro aparelho avisa o dono, sem nada do que o cliente digitou")
    void newDeviceNotice() throws Exception {
        String email = email();
        call(post("/api/auth/register"), null, registerBody(email, PASSWORD));
        MockHttpServletResponse confirmed = confirm(confirmationToken(email), PASSWORD);
        String first = deviceCookie(confirmed);
        assertThat(first).contains("HttpOnly").contains("Secure").contains("SameSite=Strict").contains("Path=/api/auth")
                .contains("Max-Age=34560000");
        String firstValue = first.substring(Devices.COOKIE.length() + 1, first.indexOf(';'));
        assertThat(ownerCount("SELECT count(*) FROM known_devices d JOIN users u ON u.id = d.user_id WHERE u.email = ? AND d.device_hash = ?",
                email, com.sskings.agendai.common.Tokens.sha256(firstValue))).as("só o hash no banco").isEqualTo(1);

        MockHttpServletResponse same = loginOn(firstValue, email, PASSWORD);
        assertThat(same.getStatus()).isEqualTo(200);
        assertThat(deviceCookie(same)).contains(firstValue);
        MockHttpServletResponse other = loginOn(null, email, PASSWORD);
        assertThat(other.getStatus()).isEqualTo(200);
        assertThat(deviceCookie(other)).doesNotContain(firstValue);
        String notice = mailBox.awaitTextTo(email, "Novo acesso");
        assertThat(notice).contains("Chrome no Windows").contains("203.0.113.x").doesNotContain("203.0.113.77")
                .doesNotContain("golpe").doesNotContain("script").contains("/esqueci-senha");
        Thread.sleep(300);
        assertThat(mailBox.countTo(email, "Novo acesso")).as("só o aparelho novo avisou").isEqualTo(1);
        assertThat(loginOn("malformado", email, PASSWORD).getStatus()).as("cookie malformado: aparelho novo").isEqualTo(200);
        assertThat(mailBox.awaitCountTo(email, "Novo acesso", 2)).isEqualTo(2);
    }

    @Test
    @DisplayName("Troca de senha (3.5d): senha atual errada conta como falha; 5 bloqueiam (429, nem confere) e avisam por e-mail; trocar avisa por e-mail")
    void changePasswordFailuresAndNotices() throws Exception {
        Session s = register();
        for (int i = 0; i < 4; i++) {
            assertError(call(put("/api/me/password"), s.token(), Map.of("currentPassword", "Errada12345", "newPassword", "Pirilampo9182")),
                    400, "Invalid password");
        }
        MockHttpServletResponse changed = call(put("/api/me/password"), s.token(), Map.of("currentPassword", PASSWORD, "newPassword", "Pirilampo9182"));
        assertThat(changed.getStatus()).isEqualTo(200);
        assertThat(mailBox.awaitTextTo(s.email(), "foi trocada")).contains("/esqueci-senha");
        String token = body(changed).get("accessToken").asString();
        assertError(call(put("/api/me/password"), token, Map.of("currentPassword", "Errada12345", "newPassword", "Vagalume99881")),
                400, "Invalid password");   // 4 + 1 sem o acerto zerar já bloquearia
        for (int i = 0; i < 4; i++) call(put("/api/me/password"), token, Map.of("currentPassword", "Errada12345", "newPassword", "Vagalume99881"));
        assertError(call(put("/api/me/password"), token, Map.of("currentPassword", "Pirilampo9182", "newPassword", "Vagalume99881")),
                429, AuthService.LOCKED);
        assertThat(login(s.email(), "Pirilampo9182", ip()).getStatus()).as("o bloqueio vale para o login também").isEqualTo(401);
        assertThat(mailBox.awaitTextTo(s.email(), "bloqueada")).contains("15 minutos").contains("/esqueci-senha");

        // bloqueio vencido: a troca volta a conferir; acertar zera a escada (o próximo bloqueio volta a 15 min)
        clock.advance(java.time.Duration.ofMinutes(16));
        token = refreshed(changed);   // o access token também venceu (15 min); a sessão continua pelo refresh
        MockHttpServletResponse again = call(put("/api/me/password"), token, Map.of("currentPassword", "Pirilampo9182", "newPassword", "Vagalume99881"));
        assertThat(again.getStatus()).isEqualTo(200);
        String token2 = body(again).get("accessToken").asString();
        for (int i = 0; i < 5; i++) call(put("/api/me/password"), token2, Map.of("currentPassword", "Errada12345", "newPassword", "Pirilampo9182"));
        clock.advance(java.time.Duration.ofMinutes(15).plusSeconds(1));
        token2 = refreshed(again);
        assertThat(call(put("/api/me/password"), token2, Map.of("currentPassword", "Vagalume99881", "newPassword", "Pirilampo9182")).getStatus())
                .as("15 min (1º degrau), não 30").isEqualTo(200);
    }

    private String refreshed(MockHttpServletResponse withCookie) throws Exception {
        MockHttpServletResponse r = refresh(refreshCookie(withCookie));
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(200);
        return body(r).get("accessToken").asString();
    }

    @Test
    @DisplayName("Troca de senha no limite por IP da autenticação: estourou, 429 antes de conferir")
    void changePasswordRateLimited() throws Exception {
        Session s = register();
        String ip = ip();
        int last = 0;
        for (int i = 0; i < 21; i++) {
            last = call(put("/api/me/password"), s.token(), Map.of("currentPassword", "Errada12345", "newPassword", "Pirilampo9182"), ip).getStatus();
            if (last == 429) break;
        }
        assertThat(last).isEqualTo(429);
    }

    @Test
    @DisplayName("Só login e confirmação gravam o cookie do aparelho; a renovação da sessão, não")
    void refreshDoesNotTouchDevice() throws Exception {
        Session s = register();
        MockHttpServletResponse r = refresh(s.refresh());
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(deviceCookie(r)).isNull();
    }
}

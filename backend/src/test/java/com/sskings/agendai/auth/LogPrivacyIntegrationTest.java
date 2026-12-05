package com.sskings.agendai.auth;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.sskings.agendai.support.IntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * O log não leva dado pessoal (3.5h1): passa pelos fluxos da conta — cadastro (novo e repetido), login certo e errado,
 * bloqueio, redefinição, troca de senha, sessões, sair — nos níveis de log configurados (os de produção) e confere
 * que nenhuma linha (mensagem, argumentos, exceção, MDC) traz o e-mail, o nome, a senha, o IP, o aparelho ou um token.
 */
class LogPrivacyIntegrationTest extends IntegrationTest {

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    @BeforeEach
    void capture() {
        appender.start();
        root.addAppender(appender);
    }

    @AfterEach
    void release() {
        root.detachAppender(appender);
    }

    private List<String> lines() {
        List<String> out = new ArrayList<>();
        List<ILoggingEvent> events;
        synchronized (appender) {   // as threads de envio ainda podem escrever
            events = List.copyOf(appender.list);
        }
        for (ILoggingEvent e : events) {
            out.add(e.getFormattedMessage());
            for (IThrowableProxy t = e.getThrowableProxy(); t != null; t = t.getCause()) out.add(ThrowableProxyUtil.asString(t));
            e.getMDCPropertyMap().forEach((k, v) -> out.add(k + "=" + v));
        }
        return out;
    }

    @Test
    @DisplayName("Nenhuma linha de log dos fluxos da conta traz e-mail, nome, senha, IP, aparelho ou token")
    void noPersonalData() throws Exception {
        String email = "zuleica.privada." + java.util.UUID.randomUUID().toString().substring(0, 8) + "@exemplo-sigiloso.com";
        String name = "Zuleica Privadíssima";
        String ip = "10.250.77.31";
        String agent = "Mozilla/5.0 (X11; Linux x86_64) NavegadorSecreto/9.9";
        Session s = register(name, email, "Ateliê Reservado");
        assertThat(call(post("/api/auth/register"), null, Map.of("name", name, "email", email, "password", PASSWORD,
                "businessName", "Outro"), ip).getStatus()).isEqualTo(202);   // e-mail já cadastrado: aviso ao dono
        for (int i = 0; i < 6; i++) {   // erra até bloquear
            call(post("/api/auth/login").header(HttpHeaders.USER_AGENT, agent), null, Map.of("email", email, "password", "Errada" + i + "x9Q"), ip);
        }
        ownerSql("UPDATE users SET locked_until = NULL WHERE email = ?", email);
        MockHttpServletResponse in = call(post("/api/auth/login").header(HttpHeaders.USER_AGENT, agent), null,
                Map.of("email", email, "password", PASSWORD), ip);
        assertThat(in.getStatus()).isEqualTo(200);
        String token = body(in).get("accessToken").asString();
        String refresh = refreshCookie(in);
        call(post("/api/auth/password/forgot"), null, Map.of("email", email), ip);
        call(post("/api/auth/password/forgot"), null, Map.of("email", "ninguem." + email), ip);
        call(post("/api/auth/password/reset"), null, Map.of("token", "x".repeat(43), "newPassword", "Outra#Senha77"), ip);
        call(put("/api/me/password"), token, Map.of("currentPassword", "Errada1x9Q", "newPassword", "Outra#Senha77"), ip);
        MockHttpServletResponse changed = call(put("/api/me/password").header(HttpHeaders.USER_AGENT, agent), token,
                Map.of("currentPassword", PASSWORD, "newPassword", "Outra#Senha77"), ip);
        assertThat(changed.getStatus()).as(changed.getContentAsString()).isEqualTo(200);
        String after = body(changed).get("accessToken").asString();
        refresh(refresh);   // refresh já revogado
        String fresh = refreshCookie(changed);
        refresh(fresh);
        refresh(fresh);     // reuso: encerra a sessão (log de aviso)
        call(get("/api/me/sessions"), after, null, ip);
        call(delete("/api/me/sessions"), after, null, ip);
        call(post("/api/auth/logout"), after, null, ip);
        // todos os e-mails da conta saíram (o log deles também entra na conferência)
        for (String subject : List.of(Signups.TAKEN_SUBJECT, AccountNotices.LOCKED, AccountNotices.NEW_DEVICE,
                PasswordReset.RESET_SUBJECT, AccountNotices.PASSWORD_CHANGED)) {
            assertThat(mailBox.awaitTextTo(email, subject)).as(subject).isNotNull();
        }

        List<String> lines = lines();
        assertThat(lines).as("o teste capturou o log").isNotEmpty();
        for (String secret : List.of(email, email.toLowerCase(), "zuleica", "Zuleica", "Privad", "exemplo-sigiloso", PASSWORD,
                "Outra#Senha77", ip, "NavegadorSecreto", token, after, s.token(), refresh, fresh)) {
            assertThat(lines).as("dado pessoal ou segredo no log: " + secret).noneMatch(l -> l.contains(secret));
        }
    }
}

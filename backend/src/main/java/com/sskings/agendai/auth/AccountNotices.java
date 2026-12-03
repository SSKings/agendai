package com.sskings.agendai.auth;

import com.sskings.agendai.common.PublicLinks;
import com.sskings.agendai.notification.AccountMail;
import com.sskings.agendai.user.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Avisos de segurança ao dono da conta (3.5d), pela fila da conta depois do commit (ADR-013): senha trocada, conta
 * bloqueada por tentativas erradas e login de aparelho novo. O texto nunca leva o que um terceiro digitou: do aparelho,
 * só o navegador e o sistema reconhecidos numa lista fechada e o IP truncado (a pessoa reconhece "foi em casa", o
 * e-mail não vira dado de localização exata).
 */
@Component
class AccountNotices {

    static final String PASSWORD_CHANGED = "Sua senha do Agendaí foi trocada";
    static final String LOCKED = "Sua conta do Agendaí foi bloqueada por tentativas erradas";
    static final String NEW_DEVICE = "Novo acesso à sua conta do Agendaí";
    private static final ZoneId BRASILIA = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd/MM/yyyy 'às' HH:mm", Locale.ROOT);

    private final AccountMail mail;
    private final String publicUrl;

    AccountNotices(AccountMail mail, @Value("${agendai.public-url}") String publicUrl) {
        this.mail = mail;
        this.publicUrl = publicUrl;
    }

    void passwordChanged(User user) {
        mail.sendAfterCommit(new AccountMail.Message(user.getEmail(), PASSWORD_CHANGED, """
                A senha da sua conta no Agendaí acabou de ser trocada (pela tela "Sua conta"), e as sessões abertas nos \
                outros aparelhos foram encerradas.

                Não foi você? Redefina a senha agora em %s e confira quem tem acesso ao seu e-mail.
                """.formatted(PublicLinks.app(publicUrl, PasswordReset.FORGOT_PAGE))));
    }

    void locked(User user, Duration lock) {
        mail.sendAfterCommit(new AccountMail.Message(user.getEmail(), LOCKED, """
                Houve várias tentativas erradas de entrar na sua conta do Agendaí, e ela ficou bloqueada por %d minutos.

                Foi você? Espere o bloqueio passar, ou desbloqueie agora criando uma senha nova em %s.
                Não foi você? Alguém pode estar tentando adivinhar a sua senha: crie uma senha nova (e forte) pelo mesmo \
                link. As sessões que você já tem abertas continuam valendo.
                """.formatted(lock.toMinutes(), PublicLinks.app(publicUrl, PasswordReset.FORGOT_PAGE))));
    }

    void newDevice(User user, Instant when, String ip, String userAgent) {
        mail.sendAfterCommit(new AccountMail.Message(user.getEmail(), NEW_DEVICE, """
                Sua conta do Agendaí foi acessada de um aparelho novo:

                    Quando: %s (horário de Brasília)
                    Aparelho: %s
                    Rede: %s

                Foi você? Não precisa fazer nada.
                Não foi você? Crie uma senha nova agora em %s — isso encerra as sessões em todos os aparelhos.
                """.formatted(WHEN.format(when.atZone(BRASILIA)), describe(userAgent), network(ip),
                PublicLinks.app(publicUrl, PasswordReset.FORGOT_PAGE))));
    }

    /** Navegador e sistema por uma lista fechada: o User-Agent é texto do cliente e nunca vai cru para o e-mail. */
    static String describe(String userAgent) {
        String ua = userAgent == null ? "" : userAgent;
        String browser = ua.contains("Edg/") ? "Edge" : ua.contains("Firefox/") ? "Firefox"
                : ua.contains("Chrome/") ? "Chrome" : ua.contains("Safari/") ? "Safari" : "navegador desconhecido";
        String system = ua.contains("Android") ? "Android" : ua.contains("iPhone") || ua.contains("iPad") ? "iOS"
                : ua.contains("Windows") ? "Windows" : ua.contains("Mac OS X") ? "macOS" : ua.contains("Linux") ? "Linux"
                : "sistema desconhecido";
        return browser + " no " + system;
    }

    /** IPv4 sem o último número (a.b.c.x); IPv6 pelo /64 — a rede, não o aparelho. */
    static String network(String ip) {
        String source = com.sskings.agendai.common.ClientSource.of(ip);
        if (source.contains(":")) return source;
        int dot = source.lastIndexOf('.');
        return dot < 0 ? "desconhecida" : source.substring(0, dot) + ".x";
    }
}

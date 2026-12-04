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

    static final String CLOSING = "Encerramento do seu estabelecimento no Agendaí";
    static final String CLOSING_CANCELLED = "Encerramento cancelado no Agendaí";

    /** A todos os donos: o encerramento foi pedido (por qualquer um deles); até a data, dá para desistir. */
    void closing(User owner, String business, Instant when) {
        mail.sendAfterCommit(new AccountMail.Message(owner.getEmail(), CLOSING, """
                Foi pedido o encerramento de "%s" no Agendaí. A página de agendamento já saiu do ar e nada de \
                agendamento novo entra.

                Em %s (horário de Brasília) o estabelecimento será apagado de vez: equipe, serviços, agenda, clientes \
                e agendamentos. Até lá, qualquer dono pode desistir e exportar os dados na tela "Estabelecimento" do \
                painel: %s

                Não foi você nem outro dono? Desista do encerramento e troque a sua senha.
                """.formatted(business, WHEN.format(when.atZone(BRASILIA)), PublicLinks.app(publicUrl, "/"))));
    }

    /** A todos os donos: alguém desistiu do encerramento. */
    void closingCancelled(User owner, String business) {
        mail.sendAfterCommit(new AccountMail.Message(owner.getEmail(), CLOSING_CANCELLED, """
                O encerramento de "%s" no Agendaí foi cancelado por um dos donos. A página de agendamento voltou ao ar.
                """.formatted(business)));
    }

    static final String ACCOUNT_DELETED = "Sua conta do Agendaí foi excluída";

    /** Ao endereço da conta que acabou de ser apagada (o e-mail vai depois do commit; o endereço fica só na mensagem). */
    void accountDeleted(User user) {
        mail.sendAfterCommit(new AccountMail.Message(user.getEmail(), ACCOUNT_DELETED, """
                A sua conta do Agendaí foi excluída, junto com o seu acesso às equipes de que participava. Os \
                agendamentos que você atendeu continuam com os estabelecimentos.

                Não foi você? Alguém usou a sua senha do Agendaí: se ela é a mesma de outros serviços (inclusive do seu \
                e-mail), troque-a lá agora, e fale com o suporte.
                """));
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
        String net = com.sskings.agendai.common.ClientSource.network(ip);
        return net == null ? "desconhecida" : net;
    }
}

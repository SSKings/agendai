package com.sskings.agendai.auth;

import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.common.PublicLinks;
import com.sskings.agendai.common.Tokens;
import com.sskings.agendai.notification.AccountMail;
import com.sskings.agendai.security.PasswordStrength;
import com.sskings.agendai.user.User;
import com.sskings.agendai.user.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Recuperação de senha por e-mail (fase 3.5a), que também desbloqueia a conta.
 * <ul>
 *   <li>Pedir ({@link #forgot}) responde sempre igual, com ou sem conta para o e-mail: na requisição só contam os
 *       limites (Redis); procurar a conta, gravar o token e mandar o e-mail acontecem em segundo plano
 *       ({@link AccountMail#prepareAndSend}), então nem o tempo nem uma falha do banco ou do SMTP revelam nada.</li>
 *   <li>O link leva um token de 256 bits no fragmento da URL ({@code /redefinir-senha#token}); no banco, só o SHA-256;
 *       vale 30 min e uma vez só.</li>
 *   <li>Redefinir ({@link #reset}) aplica a mesma política de senha do cadastro, encerra todas as sessões (access e
 *       refresh), zera o bloqueio progressivo, gasta os outros links abertos e avisa por e-mail. Trava a conta antes
 *       do token (a mesma ordem em todo lugar: dois links do mesmo usuário ao mesmo tempo não se travam em ciclo).</li>
 * </ul>
 */
@Slf4j
@Service
public class PasswordReset {

    static final String INVALID_LINK = "Invalid or expired link";
    static final String RESET_PAGE = "/redefinir-senha";
    static final String FORGOT_PAGE = "/esqueci-senha";
    static final String RESET_SUBJECT = "Redefinir sua senha do Agendaí";
    static final String DONE_SUBJECT = "Sua senha do Agendaí foi redefinida";

    private final UserRepository users;
    private final AccountTokenRepository tokens;
    private final RefreshTokens refreshTokens;
    private final AccountEmailLimits limits;
    private final AccountMail mail;
    private final Signups signups;
    private final com.sskings.agendai.db.Audit audit;
    private final PasswordEncoder encoder;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final String publicUrl;

    PasswordReset(UserRepository users, AccountTokenRepository tokens, RefreshTokens refreshTokens, AccountEmailLimits limits,
                  AccountMail mail, Signups signups, com.sskings.agendai.db.Audit audit, PasswordEncoder encoder, TransactionTemplate tx, Clock clock,
                  @Value("${agendai.public-url}") String publicUrl) {
        this.users = users;
        this.tokens = tokens;
        this.refreshTokens = refreshTokens;
        this.limits = limits;
        this.mail = mail;
        this.signups = signups;
        this.audit = audit;
        this.encoder = encoder;
        this.tx = tx;
        this.clock = clock;
        this.publicUrl = publicUrl;
    }

    /** Sem transação aqui: nenhuma conexão do banco presa durante as idas ao Redis, nada do banco no tempo da resposta. */
    public void forgot(String email, String ip) {
        if (!limits.allow(AccountEmailLimits.Kind.FORGOT, ip, email)) return;
        mail.prepareAndSend(() -> tx.execute(status -> issue(email)));
    }

    /** Em segundo plano, numa transação própria: o link para a conta do e-mail, se houver. */
    Optional<AccountMail.Message> issue(String email) {
        User user = users.findByEmail(email).orElse(null);
        if (user == null) return Optional.empty();
        String raw = Tokens.random();
        Instant now = clock.instant();
        tokens.save(AccountToken.issue(user.getId(), AccountToken.Purpose.PASSWORD_RESET, Tokens.sha256(raw), now));
        log.info("Link de redefinição de senha criado para o usuário {}", user.getId());
        return Optional.of(new AccountMail.Message(user.getEmail(), RESET_SUBJECT, """
                Recebemos um pedido para redefinir a senha da sua conta no Agendaí.

                Para criar uma senha nova, abra o link abaixo em até 30 minutos (ele vale uma vez só):

                %s

                Se sua conta foi bloqueada por tentativas erradas de entrar, redefinir a senha também a desbloqueia.

                Não foi você? Ignore este e-mail: sua senha continua a mesma.
                """.formatted(PublicLinks.app(publicUrl, RESET_PAGE, raw))));
    }

    @Transactional
    public void reset(String raw, String newPassword) {
        if (!Tokens.wellFormed(raw)) throw ApiException.badRequest(INVALID_LINK);
        String hash = Tokens.sha256(raw);
        UUID owner = tokens.findUserIdByHash(hash).orElseThrow(() -> ApiException.badRequest(INVALID_LINK));
        User user = users.findByIdForUpdate(owner).orElseThrow(() -> ApiException.badRequest(INVALID_LINK));
        Instant now = clock.instant();
        tokens.findByHashForUpdate(hash)
                .filter(t -> t.usableFor(AccountToken.Purpose.PASSWORD_RESET, now))
                .orElseThrow(() -> ApiException.badRequest(INVALID_LINK));
        PasswordStrength.problem(newPassword, user.getName(), user.getEmail()).ifPresent(p -> { throw ApiException.badRequest(p); });
        user.setPasswordHash(encoder.encode(newPassword));
        user.revokeTokens();
        user.setFailedLogins(0);
        user.setLockCount(0);
        user.setLockedUntil(null);
        // o link prova que o e-mail é dela: também confirma um cadastro pendente — mas sem o estabelecimento pendente,
        // que pode ter sido digitado por outra pessoa (cadastro em nome dela); ela o cria depois de entrar
        signups.complete(user, false);
        refreshTokens.revokeAll(user.getId());
        tokens.consumeAll(user.getId(), AccountToken.Purpose.PASSWORD_RESET, now);
        // quem redefine pelo endereço atual retoma a conta: um pedido de troca de e-mail aberto (talvez de quem tinha a
        // senha) deixa de valer
        tokens.consumeAll(user.getId(), AccountToken.Purpose.EMAIL_CHANGE, now);
        mail.sendAfterCommit(new AccountMail.Message(user.getEmail(), DONE_SUBJECT, """
                A senha da sua conta no Agendaí acabou de ser redefinida pelo link enviado a este e-mail, e todas as \
                sessões abertas foram encerradas.

                Não foi você? Redefina a senha de novo agora em %s e confira quem tem acesso ao seu e-mail.
                """.formatted(PublicLinks.app(publicUrl, FORGOT_PAGE))));
        audit.recordFor(user.getId(), "account.password_reset", user.getId());
        log.info("Senha redefinida pelo link do e-mail: usuário {}", user.getId());
    }
}

package com.sskings.agendai.auth;

import com.sskings.agendai.auth.AuthDtos.UserView;
import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.common.PublicLinks;
import com.sskings.agendai.common.Texts;
import com.sskings.agendai.common.Tokens;
import com.sskings.agendai.notification.AccountMail;
import com.sskings.agendai.user.User;
import com.sskings.agendai.user.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Nome e e-mail da conta (fase 3.5e1).
 * <ul>
 *   <li>Nome: troca direta (as mesmas regras do cadastro).</li>
 *   <li>E-mail: exige a senha atual (errar conta como falha de login) e só vale depois de o endereço novo confirmar
 *       pelo link mandado a ele (24 h, uso único, só o hash; o endereço novo espera no token). A resposta é sempre 202:
 *       se o endereço novo já tem conta, ele recebe um aviso em vez do link — nada diz a quem pediu que o e-mail
 *       existe. O endereço antigo é avisado do pedido e da troca (com o novo mascarado), e é por ele que o dono
 *       recupera a conta se não foi ele: redefinir ou trocar a senha cancela o pedido aberto.</li>
 * </ul>
 */
@Slf4j
@Service
public class EmailChanges {

    static final String CONFIRM_PAGE = "/confirmar-novo-email";
    static final String CONFIRM_SUBJECT = "Confirme o seu novo e-mail no Agendaí";
    static final String REQUESTED_SUBJECT = "Pedido de troca do e-mail da sua conta no Agendaí";
    static final String CHANGED_SUBJECT = "O e-mail da sua conta no Agendaí foi trocado";
    static final String SAME = "New email must be different from the current one";

    private final AuthService auth;
    private final UserRepository users;
    private final AccountTokenRepository tokens;
    private final AccountEmailLimits limits;
    private final AccountMail mail;
    private final com.sskings.agendai.db.Audit audit;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final String publicUrl;

    EmailChanges(AuthService auth, UserRepository users, AccountTokenRepository tokens, AccountEmailLimits limits,
                 AccountMail mail, com.sskings.agendai.db.Audit audit, TransactionTemplate tx, Clock clock, @Value("${agendai.public-url}") String publicUrl) {
        this.auth = auth;
        this.users = users;
        this.tokens = tokens;
        this.limits = limits;
        this.mail = mail;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
        this.publicUrl = publicUrl;
    }

    @Transactional
    public UserView changeName(User current, String name) {
        User user = users.findByIdForUpdate(current.getId()).orElseThrow(() -> ApiException.unauthorized("Authentication required"));
        user.setName(Texts.clean(name));
        audit.record("account.name_changed", null, user.getId());
        return UserView.of(user);
    }

    /**
     * Confere a senha (falha conta, com a linha travada), os limites do destino, e entrega o resto à fila da conta:
     * procurar se o endereço novo já tem conta, gravar o token e mandar os e-mails não entram no tempo da resposta.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public void request(User current, String newEmail, String password, String ip) {
        User user = auth.checkCurrentPassword(current.getId(), password);
        if (user.getEmail().equals(newEmail)) throw ApiException.badRequest(SAME);
        if (!limits.allow(AccountEmailLimits.Kind.EMAIL_CHANGE, ip, newEmail)) return;
        UUID id = user.getId();
        String oldEmail = user.getEmail();
        audit.record("account.email_change_requested", null, id);
        mail.prepareAndSend(() -> tx.execute(status -> prepare(id, oldEmail, newEmail)));
    }

    /** Em segundo plano, numa transação própria. */
    Optional<AccountMail.Message> prepare(UUID userId, String oldEmail, String newEmail) {
        if (users.findByIdForUpdate(userId).isEmpty()) return Optional.empty();   // em fila por conta: um link válido por vez
        if (users.findByEmail(newEmail).isPresent()) {
            return Optional.of(new AccountMail.Message(newEmail, Signups.TAKEN_SUBJECT, """
                    Alguém pediu para usar este e-mail numa conta do Agendaí, mas ele já tem uma conta. Nada mudou na sua.

                    Não foi você? Pode ignorar este e-mail.
                    """));
        }
        Instant now = clock.instant();
        tokens.consumeAll(userId, AccountToken.Purpose.EMAIL_CHANGE, now);
        String raw = Tokens.random();
        tokens.save(AccountToken.emailChange(userId, newEmail, Tokens.sha256(raw), now));
        mail.sendAfterCommit(new AccountMail.Message(oldEmail, REQUESTED_SUBJECT, """
                Foi pedida a troca do e-mail da sua conta no Agendaí para %s. A troca só vale quando o endereço novo confirmar.

                Não foi você? Crie uma senha nova agora em %s — isso cancela o pedido e encerra as sessões abertas.
                """.formatted(mask(newEmail), PublicLinks.app(publicUrl, PasswordReset.FORGOT_PAGE))));
        log.info("Pedido de troca de e-mail do usuário {}", userId);
        return Optional.of(new AccountMail.Message(newEmail, CONFIRM_SUBJECT, """
                Para usar este e-mail na sua conta do Agendaí, abra o link abaixo em até 24 horas:

                %s

                Não foi você? Ignore este e-mail: nada muda.
                """.formatted(PublicLinks.app(publicUrl, CONFIRM_PAGE, raw))));
    }

    /**
     * Confirma pelo link (sem precisar estar logado: o link prova que o endereço novo é de quem pediu). Link inválido,
     * usado, vencido, ou endereço que entretanto ganhou conta: o mesmo 400. Trava a conta antes do token.
     */
    @Transactional
    public void confirm(String raw) {
        if (!Tokens.wellFormed(raw)) throw ApiException.badRequest(PasswordReset.INVALID_LINK);
        String hash = Tokens.sha256(raw);
        UUID owner = tokens.findUserIdByHash(hash).orElseThrow(() -> ApiException.badRequest(PasswordReset.INVALID_LINK));
        User user = users.findByIdForUpdate(owner).orElseThrow(() -> ApiException.badRequest(PasswordReset.INVALID_LINK));
        Instant now = clock.instant();
        AccountToken token = tokens.findByHashForUpdate(hash)
                .filter(t -> t.usableFor(AccountToken.Purpose.EMAIL_CHANGE, now))
                .orElseThrow(() -> ApiException.badRequest(PasswordReset.INVALID_LINK));
        if (users.findByEmail(token.getNewEmail()).isPresent()) throw ApiException.badRequest(PasswordReset.INVALID_LINK);
        String oldEmail = user.getEmail();
        user.setEmail(token.getNewEmail());
        try {
            users.flush();   // unicidade do e-mail conferida aqui (outra conta pode ter pego o endereço agora)
        } catch (DataIntegrityViolationException e) {
            throw ApiException.badRequest(PasswordReset.INVALID_LINK);
        }
        tokens.consumeAll(user.getId(), AccountToken.Purpose.EMAIL_CHANGE, now);
        tokens.consumeAll(user.getId(), AccountToken.Purpose.PASSWORD_RESET, now);   // links mandados ao endereço antigo
        mail.sendAfterCommit(new AccountMail.Message(oldEmail, CHANGED_SUBJECT, """
                O e-mail da sua conta no Agendaí foi trocado para %s. Daqui em diante, entre com o endereço novo.

                Não foi você? Fale com o suporte do Agendaí e guarde este e-mail: ele prova que a conta estava neste \
                endereço.
                """.formatted(mask(token.getNewEmail()))));
        audit.recordFor(user.getId(), "account.email_changed", user.getId());
        log.info("E-mail trocado: usuário {}", user.getId());
    }

    /** "ana.souza@exemplo.com" → "a***@exemplo.com": o suficiente para reconhecer, sem entregar o endereço. */
    static String mask(String email) {
        int at = email.indexOf('@');
        return email.charAt(0) + "***" + email.substring(at);
    }
}

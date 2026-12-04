package com.sskings.agendai.auth;

import com.sskings.agendai.auth.AuthDtos.RegisterRequest;
import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.common.PublicLinks;
import com.sskings.agendai.common.Texts;
import com.sskings.agendai.common.Tokens;
import com.sskings.agendai.notification.AccountMail;
import com.sskings.agendai.security.PasswordStrength;
import com.sskings.agendai.tenant.TenantService;
import com.sskings.agendai.user.User;
import com.sskings.agendai.user.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * Cadastro com confirmação de e-mail (fase 3.5b). O cadastro responde sempre igual ("enviamos um e-mail"), com ou sem
 * conta para o endereço: na requisição só se valida a senha, calcula o hash (o mesmo custo nos dois casos) e contam os
 * limites; o resto acontece em segundo plano ({@link AccountMail#prepareAndSend}, ADR-013):
 * <ul>
 *   <li>e-mail novo → conta <b>não confirmada</b> (sem estabelecimento; o nome do negócio espera) e o link de
 *       confirmação;</li>
 *   <li>conta não confirmada → os dados do cadastro novo substituem os antigos e sai um link novo (os anteriores
 *       deixam de valer) — quem perdeu o e-mail se cadastra de novo;</li>
 *   <li>conta confirmada → nada muda nela; o dono recebe um aviso ("alguém tentou se cadastrar com o seu e-mail").</li>
 * </ul>
 * Confirmar ({@link #complete}) exige o link <b>e</b> a senha do cadastro: quem recebe o e-mail de um cadastro que
 * outra pessoa fez em seu nome não ativa, ao clicar, uma conta cuja senha está com ela.
 */
@Slf4j
@Service
public class Signups {

    static final String CONFIRM_PAGE = "/confirmar-email";
    static final String CONFIRM_SUBJECT = "Confirme seu cadastro no Agendaí";
    static final String TAKEN_SUBJECT = "Tentativa de cadastro com o seu e-mail no Agendaí";

    private final UserRepository users;
    private final AccountTokenRepository tokens;
    private final TenantService tenants;
    private final AccountEmailLimits limits;
    private final AccountMail mail;
    private final PasswordEncoder encoder;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final String publicUrl;

    Signups(UserRepository users, AccountTokenRepository tokens, TenantService tenants, AccountEmailLimits limits,
            AccountMail mail, PasswordEncoder encoder, TransactionTemplate tx, Clock clock,
            @Value("${agendai.public-url}") String publicUrl) {
        this.users = users;
        this.tokens = tokens;
        this.tenants = tenants;
        this.limits = limits;
        this.mail = mail;
        this.encoder = encoder;
        this.tx = tx;
        this.clock = clock;
        this.publicUrl = publicUrl;
    }

    /** Sem transação: nada do banco no tempo da resposta, nenhuma conexão presa durante o Redis. */
    public void register(RegisterRequest req, String ip) {
        String name = Texts.clean(req.name());
        String typed = Texts.clean(req.businessName());
        String business = typed == null || typed.isEmpty() ? null : typed;   // em branco: conta sem estabelecimento (3.5g3)
        PasswordStrength.problem(req.password(), name, req.email()).ifPresent(p -> { throw ApiException.badRequest(p); });
        // origem acima do limite (429) ou Redis fora (503) param antes do BCrypt; o limite por destino responde 202
        // como os outros casos, então o hash é calculado do mesmo jeito (o tempo não diz se o destino estourou)
        boolean send = limits.allow(AccountEmailLimits.Kind.SIGNUP, ip, req.email());
        String hash = encoder.encode(req.password());
        if (!send) return;
        mail.prepareAndSend(() -> {
            try {
                return tx.execute(status -> prepare(name, req.email(), hash, business));
            } catch (DataIntegrityViolationException e) {
                // dois primeiros cadastros do mesmo e-mail ao mesmo tempo: o FOR UPDATE não trava a linha que ainda não
                // existia e o segundo bateu na unicidade; de novo, ele acha a linha (travada) e segue como recadastro
                return tx.execute(status -> prepare(name, req.email(), hash, business));
            }
        });
    }

    /** Em segundo plano, numa transação própria (a linha da conta travada: dois cadastros do mesmo e-mail em fila). */
    Optional<AccountMail.Message> prepare(String name, String email, String passwordHash, String business) {
        User user = users.findByEmailForUpdate(email).orElse(null);
        if (user != null && user.isEmailVerified()) {
            log.info("Cadastro com e-mail de conta existente: aviso ao usuário {}", user.getId());
            return Optional.of(new AccountMail.Message(user.getEmail(), TAKEN_SUBJECT, """
                    Alguém (talvez você) tentou criar uma conta no Agendaí com este e-mail, que já tem uma. Nada mudou na \
                    sua conta.

                    Foi você? Entre em %s — esqueceu a senha? Crie uma nova em %s.

                    Não foi você? Pode ignorar este e-mail.
                    """.formatted(PublicLinks.app(publicUrl, "/entrar"), PublicLinks.app(publicUrl, "/esqueci-senha"))));
        }
        Instant now = clock.instant();
        if (user == null) {
            user = users.save(new User(name, email, passwordHash, now));
        } else {
            user.setName(name);
            user.setPasswordHash(passwordHash);
            tokens.consumeAll(user.getId(), AccountToken.Purpose.EMAIL_VERIFY, now);
        }
        user.setPendingBusinessName(business);
        String raw = Tokens.random();
        tokens.save(AccountToken.issue(user.getId(), AccountToken.Purpose.EMAIL_VERIFY, Tokens.sha256(raw), now));
        log.info("Link de confirmação de cadastro criado para o usuário {}", user.getId());
        return Optional.of(new AccountMail.Message(email, CONFIRM_SUBJECT, """
                Falta só confirmar o seu e-mail para ativar a conta no Agendaí%s.

                Abra o link abaixo em até 24 horas e entre com a senha que você escolheu no cadastro:

                %s

                Não foi você? Ignore este e-mail: sem a confirmação (e a senha do cadastro), nada é ativado.
                """.formatted(business == null ? "" : " e criar o seu estabelecimento", PublicLinks.app(publicUrl, CONFIRM_PAGE, raw))));
    }

    /**
     * Confirma a conta: marca o e-mail como confirmado, gasta os links de confirmação e, se {@code createBusiness},
     * cria o estabelecimento que esperava (pelo link de confirmação, que exige a senha do cadastro: os dados são de
     * quem confirma). Pelo link de redefinir senha, o negócio pendente é descartado: quem o digitou pode ter sido outra
     * pessoa; a dona cria o estabelecimento depois de entrar.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void complete(User user, boolean createBusiness) {
        if (user.isEmailVerified()) return;
        Instant now = clock.instant();
        String business = user.getPendingBusinessName();
        user.setPendingBusinessName(null);       // antes de confirmar: o banco não aceita confirmada com negócio pendente
        user.setEmailVerifiedAt(now);
        if (createBusiness && business != null) tenants.createFor(user, business);
        tokens.consumeAll(user.getId(), AccountToken.Purpose.EMAIL_VERIFY, now);
        log.info("Cadastro confirmado: usuário {}", user.getId());
    }
}

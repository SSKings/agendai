package com.sskings.agendai.auth;

import com.sskings.agendai.auth.AuthDtos.AuthResponse;
import com.sskings.agendai.auth.AuthDtos.ChangePasswordRequest;
import com.sskings.agendai.auth.AuthDtos.LoginRequest;
import com.sskings.agendai.auth.AuthDtos.UserView;
import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.common.Tokens;
import com.sskings.agendai.config.AgendaiProperties;
import com.sskings.agendai.security.JwtService;
import com.sskings.agendai.security.PasswordStrength;
import com.sskings.agendai.user.User;
import com.sskings.agendai.user.UserRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Login, confirmação do cadastro, renovação da sessão, logout e troca de senha (o cadastro em si: {@link Signups}).
 * <ul>
 *   <li>Login com a mesma resposta (e o mesmo custo de BCrypt) para senha errada, e-mail inexistente, conta bloqueada e
 *       conta não confirmada.</li>
 *   <li>Bloqueio por conta: N falhas seguidas → 15 min; cada bloqueio seguido dobra (até 24 h); login certo zera.</li>
 *   <li>Logout e troca de senha revogam tudo: access tokens (versão) e refresh tokens (todas as famílias).</li>
 * </ul>
 */
@Slf4j
@Service
public class AuthService {

    static final String INVALID_LOGIN = "Invalid email or password";
    static final String INVALID_LINK = PasswordReset.INVALID_LINK;
    /** Só na troca de senha (quem está logado já sabe que a conta existe); o login responde o 401 genérico. */
    static final String LOCKED = "Too many failed attempts. Try again later";
    static final String SIGNUP_PASSWORD = "Password does not match the signup";
    static final Duration MAX_LOCK = Duration.ofHours(24);

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final RefreshTokens refreshTokens;
    private final AccountTokenRepository accountTokens;
    private final Signups signups;
    private final Devices devices;
    private final AccountNotices notices;
    private final com.sskings.agendai.db.Audit audit;
    private final AgendaiProperties props;
    private final Clock clock;
    private final String dummyHash;

    public AuthService(UserRepository users, PasswordEncoder encoder, JwtService jwt, RefreshTokens refreshTokens,
                       AccountTokenRepository accountTokens, Signups signups, Devices devices, AccountNotices notices, com.sskings.agendai.db.Audit audit, AgendaiProperties props, Clock clock) {
        this.users = users;
        this.encoder = encoder;
        this.jwt = jwt;
        this.refreshTokens = refreshTokens;
        this.accountTokens = accountTokens;
        this.signups = signups;
        this.devices = devices;
        this.notices = notices;
        this.audit = audit;
        this.props = props;
        this.clock = clock;
        this.dummyHash = encoder.encode("dummy-password-for-constant-time-0000");
    }

    /** Resposta para o corpo + refresh token para o cookie (+ o cookie do aparelho, quando entra por login). */
    public record Session(AuthResponse response, String refreshToken, String device) {
        Session(AuthResponse response, String refreshToken) {
            this(response, refreshToken, null);
        }

        Session withDevice(String device) {
            return new Session(response, refreshToken, device);
        }
    }

    /**
     * Mesma resposta (401 genérico) e mesmo custo (um BCrypt) para: e-mail inexistente, senha errada, conta bloqueada
     * e conta ainda não confirmada — nada disso revela se o e-mail tem conta (3.5b). A falha só conta com a senha
     * errada fora do bloqueio; o bloqueio vencido recomeça a contagem.
     */
    @Transactional(noRollbackFor = ApiException.class)   // a falha contada precisa ser gravada mesmo com o 401
    public Session login(LoginRequest req, Devices.Origin origin) {
        // o BCrypt antes de qualquer trava: dois logins simultâneos no mesmo e-mail não esperam um pelo outro (a
        // espera diria que a conta existe) e nenhuma conexão fica presa numa linha durante o hash
        UserRepository.Credentials found = users.credentialsOf(req.email()).orElse(null);
        boolean matches = encoder.matches(req.password(), found == null ? dummyHash : found.passwordHash());
        if (found == null) throw ApiException.unauthorized(INVALID_LOGIN);
        User user = users.findByIdForUpdate(found.id()).orElseThrow(() -> ApiException.unauthorized(INVALID_LOGIN));
        // a senha mudou entre a leitura e a trava (redefinida agora): o que foi conferido já não vale
        matches = matches && user.getPasswordHash().equals(found.passwordHash());
        Instant now = clock.instant();
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)) throw ApiException.unauthorized(INVALID_LOGIN);
        if (!matches) {
            registerFailure(user, now);
            throw ApiException.unauthorized(INVALID_LOGIN);
        }
        if (!user.isEmailVerified()) throw ApiException.unauthorized(INVALID_LOGIN);
        user.setFailedLogins(0);
        user.setLockCount(0);
        user.setLockedUntil(null);
        return session(user, origin.userAgent()).withDevice(devices.recognize(user, origin, true));
    }

    /**
     * Confirma o cadastro pelo link do e-mail com a senha do cadastro e já entra. Link inválido, usado ou vencido: o
     * mesmo 400; senha errada: 400 próprio (quem tem o link é o dono do e-mail; não há o que esconder dele).
     */
    @Transactional
    public Session confirmEmail(String raw, String password, Devices.Origin origin) {
        if (!Tokens.wellFormed(raw)) throw ApiException.badRequest(INVALID_LINK);
        String hash = Tokens.sha256(raw);
        UUID owner = accountTokens.findUserIdByHash(hash).orElseThrow(() -> ApiException.badRequest(INVALID_LINK));
        User user = users.findByIdForUpdate(owner).orElseThrow(() -> ApiException.badRequest(INVALID_LINK));
        Instant now = clock.instant();
        accountTokens.findByHashForUpdate(hash)
                .filter(t -> t.usableFor(AccountToken.Purpose.EMAIL_VERIFY, now))
                .orElseThrow(() -> ApiException.badRequest(INVALID_LINK));
        if (!encoder.matches(password, user.getPasswordHash())) throw ApiException.badRequest(SIGNUP_PASSWORD);
        signups.complete(user, true);
        audit.recordFor(user.getId(), "account.signup_confirmed", user.getId());
        return session(user, origin.userAgent()).withDevice(devices.recognize(user, origin, false));
    }

    @Transactional(noRollbackFor = ApiException.class)   // a revogação por reuso precisa ser gravada com o 401
    public Session refresh(String rawRefreshToken) {
        RefreshTokens.Issued issued = refreshTokens.rotate(rawRefreshToken);
        User user = reload(issued.userId());
        return new Session(new AuthResponse(jwt.generate(user, issued.sessionId()), UserView.of(user)), issued.raw());
    }

    /** Sair (3.5h1): encerra só a sessão deste aparelho — as outras seguem (encerrá-las: lista de sessões). */
    @Transactional
    public void logout(User current, UUID sessionId) {
        refreshTokens.revoke(current.getId(), sessionId);
    }

    /**
     * Troca de senha logado: a senha atual errada conta como falha de login (sem isso, um token de acesso roubado
     * testaria senhas sem bloqueio nenhum) e, com a conta bloqueada, nem confere; trocou → aviso por e-mail.
     */
    @Transactional(noRollbackFor = ApiException.class)   // a falha contada precisa ser gravada mesmo com o 400
    public Session changePassword(User current, ChangePasswordRequest req, String userAgent) {
        User user = checkCurrentPassword(current.getId(), req.currentPassword());
        Instant now = clock.instant();
        if (encoder.matches(req.newPassword(), user.getPasswordHash())) {
            throw ApiException.badRequest("New password must be different from the current one");
        }
        PasswordStrength.problem(req.newPassword(), user.getName(), user.getEmail()).ifPresent(p -> { throw ApiException.badRequest(p); });
        user.setPasswordHash(encoder.encode(req.newPassword()));
        user.revokeTokens();
        refreshTokens.revokeAll(user.getId());
        // quem trocou a senha por desconfiar do e-mail não deixa um link de redefinição valendo na caixa
        accountTokens.consumeAll(user.getId(), AccountToken.Purpose.PASSWORD_RESET, now);
        accountTokens.consumeAll(user.getId(), AccountToken.Purpose.EMAIL_CHANGE, now);   // e um pedido de troca de e-mail aberto
        notices.passwordChanged(user);
        audit.record("account.password_changed", null, user.getId());
        return session(user, userAgent);   // só este aparelho segue logado, numa sessão nova
    }

    /**
     * Confere a senha atual de quem está logado, antes de uma mudança sensível (senha, e-mail): a linha travada; conta
     * bloqueada → 429 sem conferir; errada → conta como falha de login (o mesmo bloqueio progressivo) e 400; certa →
     * a escada do bloqueio recomeça. Devolve o usuário travado nesta transação.
     */
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = ApiException.class)
    User checkCurrentPassword(UUID userId, String password) {
        User user = users.findByIdForUpdate(userId).orElseThrow(() -> ApiException.unauthorized("Authentication required"));
        Instant now = clock.instant();
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(now)) throw ApiException.tooManyRequests(LOCKED);
        if (!encoder.matches(password, user.getPasswordHash())) {
            registerFailure(user, now);
            throw ApiException.badRequest("Invalid password");
        }
        user.setFailedLogins(0);
        user.setLockCount(0);
        user.setLockedUntil(null);
        return user;
    }

    /**
     * Como {@link #checkCurrentPassword}, numa transação só dela (que guarda a falha mesmo que quem chamou desfaça a
     * sua): para ações de outros módulos que confirmam a senha depois das próprias checagens (encerrar, 3.5g2b).
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = ApiException.class)
    public void confirmPassword(UUID userId, String password) {
        checkCurrentPassword(userId, password);
    }

    /** Usuário gerenciado nesta transação. Some só numa corrida (apagado depois de o filtro validar o token): 401. */
    private User reload(UUID id) {
        return users.findById(id).orElseThrow(() -> ApiException.unauthorized("Authentication required"));
    }

    private Session session(User user, String userAgent) {
        RefreshTokens.Issued issued = refreshTokens.start(user.getId(), AccountNotices.describe(userAgent));
        return new Session(new AuthResponse(jwt.generate(user, issued.sessionId()), UserView.of(user)), issued.raw());
    }

    private void registerFailure(User user, Instant now) {
        user.setFailedLogins(user.getFailedLogins() + 1);
        if (user.getFailedLogins() >= props.login().maxFailures()) {
            user.setLockCount(user.getLockCount() + 1);
            Duration doubled = Duration.ofMinutes(props.login().lockMinutes()).multipliedBy(1L << Math.min(user.getLockCount() - 1, 10));
            Duration lock = doubled.compareTo(MAX_LOCK) > 0 ? MAX_LOCK : doubled;
            user.setLockedUntil(now.plus(lock));
            user.setFailedLogins(0);
            log.warn("Conta {} bloqueada por {} min após {} falhas", user.getId(), lock.toMinutes(), props.login().maxFailures());
            notices.locked(user, lock);
            audit.recordFor(user.getId(), "account.locked", user.getId());
        }
    }
}

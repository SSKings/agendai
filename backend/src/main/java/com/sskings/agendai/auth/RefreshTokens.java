package com.sskings.agendai.auth;

import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.common.Tokens;
import com.sskings.agendai.config.AgendaiProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Rotação de refresh tokens (ADR-005). Cada uso troca o token por um novo da mesma família. Se um token JÁ trocado
 * aparecer de novo, alguém tem uma cópia (roubo): a família inteira é revogada e as duas pontas precisam logar de novo.
 */
@Slf4j
@Service
class RefreshTokens {

    static final String INVALID = "Invalid session";

    private final RefreshTokenRepository tokens;
    private final UserSessionRepository sessions;
    private final Duration ttl;
    private final Clock clock;

    RefreshTokens(RefreshTokenRepository tokens, UserSessionRepository sessions, AgendaiProperties props, Clock clock) {
        this.tokens = tokens;
        this.sessions = sessions;
        this.ttl = Duration.ofDays(props.refresh().ttlDays());
        this.clock = clock;
    }

    record Issued(String raw, UUID userId, UUID sessionId) {}

    /** Login novo (3.5h1): uma sessão para o aparelho ({@code device}: rótulo da lista fechada) e o primeiro token. */
    @Transactional(propagation = Propagation.MANDATORY)
    Issued start(UUID userId, String device) {
        UserSession session = sessions.save(new UserSession(userId, device, clock.instant()));
        return new Issued(issue(userId, session.getId()), userId, session.getId());
    }

    /** Usa o token e devolve o novo. Inválido, vencido, revogado ou reusado → 401 (sem dizer qual). */
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = ApiException.class)
    Issued rotate(String raw) {
        if (!Tokens.wellFormed(raw)) throw ApiException.unauthorized(INVALID);
        RefreshToken current = tokens.findByHashForUpdate(Tokens.sha256(raw)).orElseThrow(() -> ApiException.unauthorized(INVALID));
        Instant now = clock.instant();
        if (current.getUsedAt() != null) {
            tokens.revokeFamily(current.getFamilyId(), now);   // gravado mesmo com o 401 (noRollbackFor)
            sessions.revokeOne(current.getFamilyId(), now);   // a data da primeira revogação fica (conta a limpeza)
            log.warn("Refresh token reusado: família {} do usuário {} revogada", current.getFamilyId(), current.getUserId());
            throw ApiException.unauthorized(INVALID);
        }
        if (current.getRevokedAt() != null || !now.isBefore(current.getExpiresAt())) throw ApiException.unauthorized(INVALID);
        // a sessão encerrada (pela lista de aparelhos) não renova, mesmo com um token ainda não usado; UPDATE condicional:
        // nunca regrava a linha inteira (o que reabriria uma sessão encerrada entre a leitura e a escrita)
        if (sessions.touch(current.getFamilyId(), now) == 0) throw ApiException.unauthorized(INVALID);
        current.setUsedAt(now);
        return new Issued(issue(current.getUserId(), current.getFamilyId()), current.getUserId(), current.getFamilyId());
    }

    /**
     * Todas as sessões da conta (troca ou redefinição de senha). Os tokens antes das sessões: uma renovação em curso
     * trava o token dela, então ou termina antes (e a sessão é encerrada aqui depois) ou acha o token revogado.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void revokeAll(UUID userId) {
        Instant now = clock.instant();
        tokens.revokeAllOf(userId, now);
        sessions.revokeAllOf(userId, now);
    }

    /** Uma sessão da própria conta (sair; encerrar um aparelho na lista). Já encerrada ou de outra conta: false. */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean revoke(UUID userId, UUID sessionId) {
        if (sessions.findById(sessionId).filter(s -> s.getUserId().equals(userId)).isEmpty()) return false;
        Instant now = clock.instant();
        if (sessions.revokeOne(sessionId, now) == 0) return false;   // já encerrada
        tokens.revokeFamily(sessionId, now);
        return true;
    }

    /** As outras sessões da conta, menos a desta requisição. Quantas encerrou. */
    @Transactional(propagation = Propagation.MANDATORY)
    int revokeOthers(UUID userId, UUID keep) {
        Instant now = clock.instant();
        tokens.revokeOthersOf(userId, keep, now);
        return sessions.revokeOthers(userId, keep, now);
    }

    private String issue(UUID userId, UUID familyId) {
        String raw = Tokens.random();
        Instant now = clock.instant();
        tokens.save(new RefreshToken(userId, familyId, Tokens.sha256(raw), now, now.plus(ttl)));
        return raw;
    }
}

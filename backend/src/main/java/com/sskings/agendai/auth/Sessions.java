package com.sskings.agendai.auth;

import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.db.Audit;
import com.sskings.agendai.security.JwtAuthFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.sskings.agendai.config.AgendaiProperties;
import com.sskings.agendai.user.User;
import org.springframework.data.domain.PageRequest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.List;
import java.util.UUID;

/**
 * Sessões por aparelho (3.5h1): onde a conta está logada, encerrar uma (ou todas as outras) sem derrubar esta. Encerrar
 * revoga o refresh da sessão e, pelo filtro (que confere a sessão a cada requisição), o access token dela na hora.
 */
@Component
@RequiredArgsConstructor
public class Sessions implements JwtAuthFilter.SessionCheck {

    static final String NOT_FOUND = "Session not found";
    /** Teto da lista (cada login com a senha certa abre uma sessão; a limpeza leva as que não renovam mais). */
    static final int MAX_LISTED = 50;

    private final UserSessionRepository sessions;
    private final RefreshTokens refreshTokens;
    private final Audit audit;
    private final AgendaiProperties props;
    private final Clock clock;

    /** Uma sessão como a pessoa a vê: o aparelho (lista fechada), quando entrou, o último uso e se é esta. */
    public record SessionView(UUID id, String device, Instant createdAt, Instant lastUsedAt, boolean current) {}

    @Override
    @Transactional(readOnly = true)
    public Optional<User> userOf(UUID sessionId, UUID userId) {
        return sessions.userOfActive(sessionId, userId);
    }

    /** As sessões que ainda renovam (a de refresh vencido já não é "conectada"), até {@link #MAX_LISTED}. */
    @Transactional(readOnly = true)
    public List<SessionView> list(UUID userId, UUID current) {
        Instant since = clock.instant().minus(Duration.ofDays(props.refresh().ttlDays()));
        return sessions.activeOf(userId, since, PageRequest.of(0, MAX_LISTED)).stream()
                .map(s -> new SessionView(s.getId(), s.getDevice(), s.getCreatedAt(), s.getLastUsedAt(), s.getId().equals(current)))
                .toList();
    }

    /** Encerra uma sessão da própria conta (inclusive esta, como sair). De outra conta ou já encerrada: 404. */
    @Transactional
    public void revoke(UUID userId, UUID sessionId) {
        if (!refreshTokens.revoke(userId, sessionId)) throw ApiException.notFound(NOT_FOUND);
        audit.recordFor(userId, "account.session_revoked", sessionId);
    }

    /** Encerra todas as outras sessões da conta ("sair dos outros aparelhos"). */
    @Transactional
    public void revokeOthers(UUID userId, UUID current) {
        if (refreshTokens.revokeOthers(userId, current) > 0) audit.recordFor(userId, "account.sessions_revoked", userId);
    }
}

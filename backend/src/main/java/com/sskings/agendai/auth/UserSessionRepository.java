package com.sskings.agendai.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import com.sskings.agendai.user.User;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface UserSessionRepository extends JpaRepository<UserSession, UUID> {

    /**
     * A cada requisição autenticada (o filtro): a conta, só se a sessão do token é dela e segue ativa — uma consulta
     * (chaves primárias), não duas.
     */
    @Query("select u from User u, UserSession s where u.id = :user and s.id = :id and s.userId = u.id and s.revokedAt is null")
    Optional<User> userOfActive(@Param("id") UUID sessionId, @Param("user") UUID userId);

    /** As que ainda renovam (último uso dentro da validade do refresh), mais recentes primeiro, com teto. */
    @Query("select s from UserSession s where s.userId = :user and s.revokedAt is null and s.lastUsedAt > :since order by s.lastUsedAt desc, s.id")
    List<UserSession> activeOf(@Param("user") UUID userId, @Param("since") Instant since, Pageable page);

    /** Renovou: último uso — só em sessão ainda ativa (nunca reabre uma encerrada no meio). */
    @Modifying
    @Query("update UserSession s set s.lastUsedAt = :now where s.id = :id and s.revokedAt is null")
    int touch(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying
    @Query("update UserSession s set s.revokedAt = :now where s.id = :id and s.revokedAt is null")
    int revokeOne(@Param("id") UUID id, @Param("now") Instant now);

    /** Exportação dos dados da conta (LGPD). */
    List<UserSession> findByUserIdOrderByCreatedAtDesc(UUID userId);

    @Modifying
    @Query("update UserSession s set s.revokedAt = :now where s.userId = :user and s.revokedAt is null")
    int revokeAllOf(@Param("user") UUID userId, @Param("now") Instant now);

    @Modifying
    @Query("update UserSession s set s.revokedAt = :now where s.userId = :user and s.id <> :keep and s.revokedAt is null")
    int revokeOthers(@Param("user") UUID userId, @Param("keep") UUID keep, @Param("now") Instant now);
}

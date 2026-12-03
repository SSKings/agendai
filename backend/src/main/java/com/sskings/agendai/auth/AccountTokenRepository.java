package com.sskings.agendai.auth;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

interface AccountTokenRepository extends JpaRepository<AccountToken, UUID> {

    /** Só o dono do link, sem trazer a linha: quem redefine trava a conta antes do token (ordem fixa, sem ciclo). */
    @Query("select t.userId from AccountToken t where t.tokenHash = :hash")
    Optional<UUID> findUserIdByHash(@Param("hash") String hash);

    /** Linha travada: dois usos simultâneos do mesmo link não valem duas vezes. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from AccountToken t where t.tokenHash = :hash")
    Optional<AccountToken> findByHashForUpdate(@Param("hash") String hash);

    /** Usar um link gasta todos os outros da mesma finalidade ainda abertos (pedidos repetidos). */
    @Modifying
    @Query("update AccountToken t set t.usedAt = :now where t.userId = :user and t.purpose = :purpose and t.usedAt is null and t.expiresAt > :now")
    int consumeAll(@Param("user") UUID userId, @Param("purpose") AccountToken.Purpose purpose, @Param("now") Instant now);
}

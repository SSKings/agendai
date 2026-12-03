package com.sskings.agendai.user;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {

    Optional<User> findByEmail(String email);

    /** Só o necessário para conferir a senha, sem trazer (nem travar) a linha: o BCrypt do login roda fora da trava. */
    record Credentials(UUID id, String passwordHash) {}

    @Query("select new com.sskings.agendai.user.UserRepository$Credentials(u.id, u.passwordHash) from User u where u.email = :email")
    Optional<Credentials> credentialsOf(@Param("email") String email);

    /** Linha travada ao redefinir a senha: não se mistura com um login contando falhas ao mesmo tempo. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") UUID id);

    /** Linha travada durante o login: tentativas simultâneas não escapam da contagem de falhas. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.email = :email")
    Optional<User> findByEmailForUpdate(@Param("email") String email);
}

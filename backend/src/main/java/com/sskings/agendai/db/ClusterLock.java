package com.sskings.agendai.db;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Trava entre instâncias para uma tarefa que deve ter um executor só por vez: advisory lock do PostgreSQL, preso à
 * transação de quem chamou — solta sozinha no commit ou no rollback, inclusive se a instância cair. Não espera: quem
 * não pegou pula a passada (a próxima passada de alguém faz o trabalho).
 * <p>
 * Dura só a transação: uma tarefa em várias transações pega a trava de novo em cada uma. Trabalho por linha (cada
 * lembrete, cada evento) não precisa dela: {@code FOR UPDATE SKIP LOCKED} divide as linhas entre as instâncias.
 * Chave de dois números ({@link #APP}, nome): não colide com as travas de outros (o Flyway usa a de um número só).
 */
@Component
public class ClusterLock {

    /** "AGND": o espaço de chaves do Agendaí. */
    public static final int APP = 0x41474E44;

    @PersistenceContext
    private EntityManager em;

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean tryLock(String name) {
        return (Boolean) em.createNativeQuery("SELECT pg_try_advisory_xact_lock(:app, hashtext(:name))")
                .setParameter("app", APP).setParameter("name", name).getSingleResult();
    }
}

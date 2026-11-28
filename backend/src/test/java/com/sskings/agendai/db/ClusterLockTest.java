package com.sskings.agendai.db;

import com.sskings.agendai.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.PreparedStatement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A trava entre instâncias, vista de outra conexão (outra instância). */
class ClusterLockTest extends IntegrationTest {

    @Autowired ClusterLock lock;
    @Autowired TransactionTemplate tx;

    boolean take(String name) {
        return Boolean.TRUE.equals(tx.execute(s -> lock.tryLock(name)));
    }

    Connection other() throws Exception {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    /** Executa uma função de advisory lock de sessão, na outra conexão, com a chave do Agendaí (ou só o hash). */
    static boolean call(Connection c, String function, String name, boolean appKey) throws Exception {
        String sql = switch (function + (appKey ? "/app" : "")) {   // SQL fixo por caso: nada montado por concatenação
            case "pg_try_advisory_lock/app" -> "SELECT pg_try_advisory_lock(?, hashtext(?))";
            case "pg_advisory_lock/app" -> "SELECT pg_advisory_lock(?, hashtext(?))";
            case "pg_advisory_unlock/app" -> "SELECT pg_advisory_unlock(?, hashtext(?))";
            case "pg_advisory_lock" -> "SELECT pg_advisory_lock(hashtext(?))";
            case "pg_advisory_unlock" -> "SELECT pg_advisory_unlock(hashtext(?))";
            default -> throw new IllegalArgumentException(function);
        };
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            int i = 1;
            if (appKey) ps.setInt(i++, ClusterLock.APP);
            ps.setString(i, name);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return !(rs.getObject(1) instanceof Boolean b) || b;   // as de travar sem "try" não devolvem nada
            }
        }
    }

    /** Outra instância tenta a mesma trava (de sessão, para ver se está livre) e solta na hora. */
    static boolean free(Connection c, String name) throws Exception {
        boolean got = call(c, "pg_try_advisory_lock", name, true);
        if (got) call(c, "pg_advisory_unlock", name, true);
        return got;
    }

    @Test
    @DisplayName("Outra instância com a trava: quem chega pula; outro nome não é afetado; soltou, pega")
    void exclusive() throws Exception {
        try (Connection c = other()) {
            call(c, "pg_advisory_lock", "limpeza-teste", true);
            assertThat(take("limpeza-teste")).isFalse();
            assertThat(take("outro-job")).isTrue();
            call(c, "pg_advisory_unlock", "limpeza-teste", true);
        }
        assertThat(take("limpeza-teste")).isTrue();
    }

    @Test
    @DisplayName("Presa à transação: durante ela, outra instância não pega; no commit e no rollback, solta")
    void releasedWithTransaction() throws Exception {
        try (Connection c = other()) {
            tx.executeWithoutResult(s -> {
                assertThat(lock.tryLock("job-x")).isTrue();
                try {
                    assertThat(free(c, "job-x")).as("durante a transação").isFalse();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            assertThat(free(c, "job-x")).as("depois do commit").isTrue();
            tx.executeWithoutResult(s -> {
                lock.tryLock("job-x");
                s.setRollbackOnly();
            });
            assertThat(free(c, "job-x")).as("depois do rollback").isTrue();
        }
    }

    @Test
    @DisplayName("Espaço de chaves próprio: a trava de um número só com o mesmo hash (como a do Flyway) não conflita")
    void ownKeySpace() throws Exception {
        try (Connection c = other()) {
            call(c, "pg_advisory_lock", "job-y", false);
            assertThat(take("job-y")).isTrue();
            call(c, "pg_advisory_unlock", "job-y", false);
        }
    }

    @Test
    @DisplayName("Fora de transação, recusa (a trava é presa à transação de quem chama)")
    void needsTransaction() {
        assertThatThrownBy(() -> lock.tryLock("x")).isInstanceOf(IllegalTransactionStateException.class);
    }
}

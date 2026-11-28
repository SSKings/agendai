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
import java.sql.Statement;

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

    /** Outra instância tenta a mesma trava (de sessão, para ver se está livre) e solta na hora. */
    static boolean free(Statement st, String name) throws Exception {
        try (ResultSet rs = st.executeQuery("SELECT pg_try_advisory_lock(" + ClusterLock.APP + ", hashtext('" + name + "'))")) {
            rs.next();
            boolean got = rs.getBoolean(1);
            if (got) st.execute("SELECT pg_advisory_unlock(" + ClusterLock.APP + ", hashtext('" + name + "'))");
            return got;
        }
    }

    @Test
    @DisplayName("Outra instância com a trava: quem chega pula; outro nome não é afetado; soltou, pega")
    void exclusive() throws Exception {
        try (Connection c = other(); Statement st = c.createStatement()) {
            st.execute("SELECT pg_advisory_lock(" + ClusterLock.APP + ", hashtext('limpeza-teste'))");
            assertThat(take("limpeza-teste")).isFalse();
            assertThat(take("outro-job")).isTrue();
            st.execute("SELECT pg_advisory_unlock(" + ClusterLock.APP + ", hashtext('limpeza-teste'))");
        }
        assertThat(take("limpeza-teste")).isTrue();
    }

    @Test
    @DisplayName("Presa à transação: durante ela, outra instância não pega; no commit e no rollback, solta")
    void releasedWithTransaction() throws Exception {
        try (Connection c = other(); Statement st = c.createStatement()) {
            tx.executeWithoutResult(s -> {
                assertThat(lock.tryLock("job-x")).isTrue();
                try {
                    assertThat(free(st, "job-x")).as("durante a transação").isFalse();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            assertThat(free(st, "job-x")).as("depois do commit").isTrue();
            tx.executeWithoutResult(s -> {
                lock.tryLock("job-x");
                s.setRollbackOnly();
            });
            assertThat(free(st, "job-x")).as("depois do rollback").isTrue();
        }
    }

    @Test
    @DisplayName("Espaço de chaves próprio: a trava de um número só com o mesmo hash (como a do Flyway) não conflita")
    void ownKeySpace() throws Exception {
        try (Connection c = other(); Statement st = c.createStatement()) {
            st.execute("SELECT pg_advisory_lock(hashtext('job-y'))");
            assertThat(take("job-y")).isTrue();
            st.execute("SELECT pg_advisory_unlock(hashtext('job-y'))");
        }
    }

    @Test
    @DisplayName("Fora de transação, recusa (a trava é presa à transação de quem chama)")
    void needsTransaction() {
        assertThatThrownBy(() -> lock.tryLock("x")).isInstanceOf(IllegalTransactionStateException.class);
    }
}

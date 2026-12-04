package com.sskings.agendai.db;

import com.sskings.agendai.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Os papéis do banco de produção (V12, deploy/db-init/01-roles.sh), por sondas com um grupo só cada (test-roles.sql),
 * lidos do catálogo: toda função e toda tabela do Agendaí têm de estar classificadas aqui — uma nova sem classificação
 * falha com o nome dela. O banco dos testes nasce como um de antes da 3c1 (funções abertas a PUBLIC): quem fecha é a
 * migração.
 */
class WorkerDatabaseRoleTest extends IntegrationTest {

    /** Quem executa cada função (V12). Função nova: classifique aqui e dê o GRANT na migração dela. */
    static final Map<String, String> FUNCTIONS = Map.ofEntries(
            Map.entry("app_user", "api"), Map.entry("app_tenant", "api"), Map.entry("tenant_unclaimed", "api"),
            Map.entry("slug_taken", "api"), Map.entry("redeem_invite", "api"), Map.entry("tenant_by_slug", "api"),
            Map.entry("expire_pending_bookings", "worker"), Map.entry("anonymize_stale_customers", "worker"),
            Map.entry("outbox_claim", "worker"), Map.entry("outbox_published", "worker"), Map.entry("outbox_backlog", "worker"),
            Map.entry("outbox_purge", "worker"), Map.entry("processed_events_purge", "worker"),
            Map.entry("reminders_claim", "worker"), Map.entry("outbox_enqueue", "worker"), Map.entry("reminders_purge", "worker"),
            Map.entry("reminder_link", "worker"), Map.entry("reminder_opt_out", "api"),
            Map.entry("reminder_address_hash", "nenhum"),
            Map.entry("app_role", "api"), Map.entry("audit_write", "api"), Map.entry("audit_recent", "api"),
            Map.entry("audit_purge", "worker"), Map.entry("memberships_keep_owner", "nenhum"),
            Map.entry("tenants_purge_closed", "worker"), Map.entry("accounts_cleanup", "worker"),
            Map.entry("invites_purge", "worker"));   // só dentro das funções acima (que rodam como o dono)

    /** Tabelas fora da regra "a API faz DML, o worker nada". */
    static final Map<String, String> WORKER_TABLES = Map.of("processed_events", "INSERT");
    static final List<String> OWNER_ONLY = List.of("flyway_schema_history", "processed_events", "reminders_sent", "reminder_links",
            "reminder_opt_outs", "audit_log", "retired_slugs");
    static final List<String> PRIVILEGES = List.of("SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER");

    Connection as(String user, String password) throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), user, password);
    }

    Connection owner() throws SQLException {
        return as("agendai_owner", "owner-test");
    }

    /** Roda o SQL (cada um é um literal fixo dos testes abaixo) e devolve a primeira coluna, como texto. */
    static String run(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) ps.setObject(i + 1, params[i]);
            if (!ps.execute()) return String.valueOf(ps.getUpdateCount());
            try (ResultSet rs = ps.getResultSet()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    static List<String> column(Connection c, String sql) throws SQLException {
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(rs.getString(1));
        }
        return out;
    }

    @Test
    @DisplayName("Funções: cada uma executa só para o papel dela (nenhuma para PUBLIC), e toda função do Agendaí está classificada")
    void functionMatrix() throws Exception {
        try (Connection c = owner()) {
            List<String> names = column(c, "SELECT p.proname FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace "
                    + "WHERE n.nspname = 'public' AND pg_get_userbyid(p.proowner) = current_user ORDER BY 1");
            assertThat(names).as("função nova: classifique em FUNCTIONS e dê o GRANT na migração")
                    .containsExactlyInAnyOrderElementsOf(FUNCTIONS.keySet());
            Map<String, String> wrong = new LinkedHashMap<>();
            for (String fn : names) {
                boolean api = "t".equals(run(c, "SELECT bool_or(has_function_privilege('agendai_api_probe', p.oid, 'EXECUTE')) "
                        + "FROM pg_proc p WHERE p.proname = ?", fn));
                boolean worker = "t".equals(run(c, "SELECT bool_or(has_function_privilege('agendai_worker_probe', p.oid, 'EXECUTE')) "
                        + "FROM pg_proc p WHERE p.proname = ?", fn));
                boolean open = "t".equals(run(c, "SELECT bool_or(p.proacl IS NULL OR EXISTS (SELECT 1 FROM aclexplode(p.proacl) a "
                        + "WHERE a.grantee = 0)) FROM pg_proc p WHERE p.proname = ?", fn));
                String expected = FUNCTIONS.get(fn);
                if (open || api != "api".equals(expected) || worker != "worker".equals(expected)) {
                    wrong.put(fn, "público=" + open + " api=" + api + " worker=" + worker + " (esperado só " + expected + ")");
                }
            }
            assertThat(wrong).isEmpty();
        }
    }

    @Test
    @DisplayName("Tabelas: a API faz DML em tudo menos a idempotência e o histórico do Flyway; o worker, só INSERT na idempotência")
    void tableMatrix() throws Exception {
        try (Connection c = owner()) {
            List<String> tables = column(c, "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1");
            assertThat(tables).as("a consulta acha as tabelas").contains("bookings", "customers", "processed_events", "outbox_events");
            Map<String, String> wrong = new LinkedHashMap<>();
            for (String t : tables) {
                for (String priv : PRIVILEGES) {
                    boolean api = "t".equals(run(c, "SELECT has_table_privilege('agendai_api_probe', ?::regclass, ?)", "public." + t, priv));
                    boolean worker = "t".equals(run(c, "SELECT has_table_privilege('agendai_worker_probe', ?::regclass, ?)", "public." + t, priv));
                    boolean apiExpected = !OWNER_ONLY.contains(t) && List.of("SELECT", "INSERT", "UPDATE", "DELETE").contains(priv);
                    boolean workerExpected = priv.equals(WORKER_TABLES.get(t));
                    if (api != apiExpected) wrong.put(t + " " + priv + " (api)", String.valueOf(api));
                    if (worker != workerExpected) wrong.put(t + " " + priv + " (worker)", String.valueOf(worker));
                }
            }
            assertThat(wrong).isEmpty();
        }
    }

    @Test
    @DisplayName("Worker: as funções dele e o INSERT exato do EmailWorker (repetido não falha) rodam com o papel dele")
    void workerCanDoItsJobs() throws Exception {
        try (Connection c = as("agendai_worker_probe", "worker-probe-test")) {
            assertThat(run(c, "SELECT pending FROM outbox_backlog()")).isNotNull();
            // cortes no passado: prova a permissão sem apagar o que os outros testes deixaram
            assertThat(run(c, "SELECT outbox_purge(now() - interval '100 years', 1)")).isEqualTo("0");
            assertThat(run(c, "SELECT processed_events_purge(now() - interval '100 years', 1)")).isEqualTo("0");
            assertThat(run(c, "SELECT expire_pending_bookings(now() - interval '100 years')")).isEqualTo("0");
            assertThat(run(c, "SELECT anonymize_stale_customers(now() - interval '100 years', 1)")).isEqualTo("0");
            assertThatThrownBy(() -> run(c, "SELECT reminder_opt_out(gen_random_uuid(), 'y', true)")).hasMessageContaining("permission denied");
            c.setAutoCommit(false);
            run(c, "SELECT count(*) FROM outbox_claim(1)");
            assertThat(run(c, "SELECT outbox_published(ARRAY[]::uuid[], now())")).isEqualTo("0");
            c.rollback();
            c.setAutoCommit(true);
            UUID id = UUID.randomUUID();
            String insert = "INSERT INTO processed_events (consumer, event_id, processed_at) VALUES ('sonda', ?, now()) ON CONFLICT DO NOTHING";
            assertThat(run(c, insert, id)).isEqualTo("1");
            assertThat(run(c, insert, id)).as("entregue de novo: nada, sem erro").isEqualTo("0");
            assertThatThrownBy(() -> run(c, "SELECT count(*) FROM customers")).hasMessageContaining("permission denied");
        }
    }

    @Test
    @DisplayName("API: as funções dela rodam com o papel dela; as do worker, não")
    void apiCanDoItsJobs() throws Exception {
        try (Connection c = as("agendai_api_probe", "api-probe-test")) {
            assertThat(run(c, "SELECT count(*) FROM tenants")).as("RLS: sem estabelecimento, nada — mas sem erro").isEqualTo("0");
            assertThat(run(c, "SELECT tenant_by_slug('nao-existe')")).isNull();
            assertThat(run(c, "SELECT slug_taken('nao-existe')")).isEqualTo("f");
            assertThat(run(c, "SELECT tenant_unclaimed(gen_random_uuid())")).isNotNull();
            assertThat(run(c, "SELECT app_user()")).isNull();
            assertThat(run(c, "SELECT count(*) FROM redeem_invite('nao-existe', now())")).isNotNull();
            assertThat(run(c, "SELECT reminder_opt_out(gen_random_uuid(), 'token', true)")).as("link desconhecido: nada").isEqualTo("f");
            assertThatThrownBy(() -> run(c, "SELECT reminder_link(gen_random_uuid(), 'x@y.z')")).hasMessageContaining("permission denied");
            assertThatThrownBy(() -> run(c, "SELECT processed_events_purge('infinity', 10000)")).hasMessageContaining("permission denied");
        }
    }
}

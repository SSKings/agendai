package com.sskings.agendai.db;

import com.sskings.agendai.support.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.testcontainers.containers.Container;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * O script de produção (deploy/db-init/01-roles.sh) num PostgreSQL próprio, na ordem de uma vida real: banco de dev
 * (sem worker), depois produção (com worker), um banco antigo com permissões da 3b2, e as configurações recusadas.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DbInitRolesTest {

    static GenericContainer<?> db;

    @BeforeAll
    static void start() {
        db = new GenericContainer<>(DockerImageName.parse(TestcontainersConfiguration.POSTGRES_IMAGE))
                .withEnv("POSTGRES_USER", "postgres").withEnv("POSTGRES_PASSWORD", "admin-test").withEnv("POSTGRES_DB", "agendai")
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("../deploy/db-init/01-roles.sh")), "/roles.sh")
                .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*", 2)
                        .withStartupTimeout(Duration.ofMinutes(2)));
        db.start();
    }

    @AfterAll
    static void stop() {
        db.stop();
    }

    /** Roda o script com as variáveis dadas ("NOME=valor"); sem worker se não vier. */
    static Container.ExecResult roles(String... env) throws Exception {
        String vars = "POSTGRES_USER=postgres POSTGRES_DB=agendai DATABASE_MIGRATION_USERNAME=agendai_owner "
                + "DATABASE_MIGRATION_PASSWORD=owner-pw DATABASE_USERNAME=agendai_app DATABASE_PASSWORD=app-pw " + String.join(" ", env);
        return db.execInContainer("bash", "-c", vars + " bash /roles.sh");
    }

    /** Consulta como superusuário (o SQL é literal de cada teste) e devolve a saída sem espaços. */
    static String sql(String user, String query) throws Exception {
        Container.ExecResult r = db.execInContainer("psql", "-q", "-U", user, "-d", "agendai", "-tAc", query);
        assertThat(r.getExitCode()).as(r.getStderr()).isZero();
        return r.getStdout().strip();
    }

    static String sql(String query) throws Exception {
        return sql("postgres", query);
    }

    @Test
    @Order(1)
    @DisplayName("Dev (sem worker): a API entra nos dois grupos; ninguém mais conecta; função nova do dono nasce fechada")
    void devAllInOne() throws Exception {
        Container.ExecResult r = roles();
        assertThat(r.getExitCode()).as(r.getStderr()).isZero();
        assertThat(sql("SELECT pg_has_role('agendai_app', 'agendai_role_api', 'MEMBER')")).isEqualTo("t");
        assertThat(sql("SELECT pg_has_role('agendai_app', 'agendai_role_worker', 'MEMBER')")).isEqualTo("t");
        assertThat(sql("SELECT rolcanlogin FROM pg_roles WHERE rolname = 'agendai_role_api'")).isEqualTo("f");
        sql("CREATE ROLE intruso LOGIN");
        assertThat(sql("SELECT has_database_privilege('intruso', 'agendai', 'CONNECT')")).isEqualTo("f");
        assertThat(sql("SELECT has_database_privilege('agendai_app', 'agendai', 'CONNECT')")).isEqualTo("t");
        // o dono cria uma função (como uma migração faria): sem GRANT, ninguém além dele executa
        String open = sql("agendai_owner", "BEGIN; CREATE FUNCTION public.f_teste() RETURNS int LANGUAGE sql AS 'SELECT 1'; "
                + "SELECT has_function_privilege('intruso', 'public.f_teste()', 'EXECUTE'); ROLLBACK;");
        assertThat(open).as("EXECUTE padrão de PUBLIC retirado").contains("f").doesNotContain("t");
    }

    @Test
    @Order(2)
    @DisplayName("Produção (com worker): login próprio no grupo do worker, a API sai dele; rodar de novo não muda nada")
    void productionWithWorker() throws Exception {
        for (int run = 0; run < 2; run++) {
            Container.ExecResult r = roles("DATABASE_WORKER_USERNAME=agendai_worker", "DATABASE_WORKER_PASSWORD=worker-pw");
            assertThat(r.getExitCode()).as(r.getStderr()).isZero();
        }
        assertThat(sql("SELECT pg_has_role('agendai_app', 'agendai_role_worker', 'MEMBER')")).isEqualTo("f");
        assertThat(sql("SELECT pg_has_role('agendai_worker', 'agendai_role_worker', 'MEMBER')")).isEqualTo("t");
        assertThat(sql("SELECT pg_has_role('agendai_worker', 'agendai_role_api', 'MEMBER')")).isEqualTo("f");
        assertThat(sql("SELECT rolbypassrls OR rolsuper FROM pg_roles WHERE rolname = 'agendai_worker'")).isEqualTo("f");
    }

    @Test
    @Order(3)
    @DisplayName("Banco antigo: DML direta no login da API vira do grupo; tabela do worker não volta para a API")
    void upgradesLegacyGrants() throws Exception {
        sql("agendai_owner", "CREATE TABLE public.legada (id int); GRANT SELECT, INSERT ON public.legada TO agendai_app; "
                + "CREATE TABLE public.so_worker (id int); GRANT INSERT ON public.so_worker TO agendai_role_worker; "
                + "GRANT ALL ON public.so_worker TO agendai_app; "
                + "CREATE TABLE public.so_dono (id int); REVOKE ALL ON public.so_dono FROM agendai_role_api");   // como a V13
        Container.ExecResult r = roles("DATABASE_WORKER_USERNAME=agendai_worker", "DATABASE_WORKER_PASSWORD=worker-pw");
        assertThat(r.getExitCode()).as(r.getStderr()).isZero();
        assertThat(sql("SELECT has_table_privilege('agendai_app', 'public.legada', 'DELETE')")).as("pelo grupo").isEqualTo("t");
        assertThat(sql("SELECT count(*) FROM pg_class c, aclexplode(c.relacl) a WHERE c.relname = 'legada' "
                + "AND a.grantee = 'agendai_app'::regrole::oid")).as("nada direto no login").isEqualTo("0");
        assertThat(sql("SELECT has_table_privilege('agendai_app', 'public.so_worker', 'SELECT')")).isEqualTo("f");
        assertThat(sql("SELECT has_table_privilege('agendai_worker', 'public.so_worker', 'INSERT')")).isEqualTo("t");
        assertThat(sql("SELECT has_table_privilege('agendai_app', 'public.so_dono', 'SELECT')"))
                .as("tabela só do dono (como reminders_sent) não ganha a API ao rodar de novo").isEqualTo("f");
        assertThat(sql("SELECT count(*) FROM pg_default_acl d, aclexplode(d.defaclacl) a "
                + "WHERE a.grantee = 'agendai_app'::regrole::oid")).as("privilégios padrão antigos saíram").isEqualTo("0");
    }

    @Test
    @Order(4)
    @DisplayName("Recusa: worker igual à API, worker sem senha, nome de grupo como login")
    void rejectsBadConfiguration() throws Exception {
        for (String[] bad : new String[][]{
                {"DATABASE_WORKER_USERNAME=agendai_app", "DATABASE_WORKER_PASSWORD=x"},
                {"DATABASE_WORKER_USERNAME=agendai_owner", "DATABASE_WORKER_PASSWORD=x"},
                {"DATABASE_WORKER_USERNAME=agendai_worker"},
                {"DATABASE_WORKER_USERNAME=agendai_role_worker", "DATABASE_WORKER_PASSWORD=x"},
                {"DATABASE_USERNAME=agendai_role_api"}}) {
            Container.ExecResult r = roles(bad);
            assertThat(r.getExitCode()).as(String.join(" ", bad) + " " + r.getStderr()).isEqualTo(1);
        }
        assertThat(sql("SELECT rolcanlogin FROM pg_roles WHERE rolname = 'agendai_role_worker'")).isEqualTo("f");
    }
}

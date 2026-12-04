package com.sskings.agendai.tenant;

import com.sskings.agendai.db.DbSession;
import com.sskings.agendai.support.IntegrationTest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Sair da equipe, segundo dono e transferir a propriedade (3.5g1, V21, docs/seguranca.md). */
class TeamIntegrationTest extends IntegrationTest {

    @Autowired TransactionTemplate tx;
    @Autowired DbSession db;
    @PersistenceContext EntityManager em;

    /** Ana é dona; Carlos entrou pelo convite e está vinculado ao profissional João; Beto não tem conta. */
    record Shop(Session ana, Session carlos, String joao, String beto) {
        String base() {
            return "/api/tenants/" + ana.tenantId();
        }
    }

    Shop shop() throws Exception {
        Session ana = register();
        String base = "/api/tenants/" + ana.tenantId();
        String joao = body(call(post(base + "/professionals"), ana.token(), Map.of("name", "João", "active", true,
                "serviceIds", List.of()))).get("id").asString();
        String beto = body(call(post(base + "/professionals"), ana.token(), Map.of("name", "Beto", "active", true,
                "serviceIds", List.of()))).get("id").asString();
        String code = body(call(post(base + "/professionals/" + joao + "/invite"), ana.token(), null)).get("code").asString();
        Session carlos = register("Carlos Lima", email(), "Barbearia do Carlos");
        assertThat(call(post("/api/invites/accept"), carlos.token(), Map.of("code", code)).getStatus()).isEqualTo(200);
        return new Shop(ana, carlos, joao, beto);
    }

    MockHttpServletResponse makeOwner(Shop s, Session who, String professional) throws Exception {
        return call(post(s.base() + "/professionals/" + professional + "/owner"), who.token(), null);
    }

    MockHttpServletResponse leave(Shop s, Session who) throws Exception {
        return call(delete(s.base() + "/membership"), who.token(), null);
    }

    MockHttpServletResponse stepDown(Shop s, Session who) throws Exception {
        return call(post(s.base() + "/membership/step-down"), who.token(), null);
    }

    void assertError(MockHttpServletResponse r, int status, String message) throws Exception {
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(status);
        assertThat(body(r).get("message").asString()).isEqualTo(message);
    }

    String roleOf(Session who, String tenantId) throws Exception {
        for (JsonNode t : body(call(get("/api/me"), who.token(), null)).get("tenants")) {
            if (t.get("id").asString().equals(tenantId)) return t.get("role").asString();
        }
        return null;
    }

    long audited(Shop s, String action) throws Exception {
        return ownerCount("SELECT count(*) FROM audit_log WHERE tenant_id = ?::uuid AND action = ?", s.ana().tenantId(), action);
    }

    @Test
    @DisplayName("Segundo dono: o dono torna dona a conta do profissional; só o dono pode; sem conta → 404; de novo não muda nada")
    void secondOwner() throws Exception {
        Shop s = shop();
        assertError(makeOwner(s, s.carlos(), s.joao()), 403, TenantAccess.OWNERS_ONLY);
        assertError(makeOwner(s, s.ana(), s.beto()), 404, "Professional has no linked account");
        assertError(makeOwner(s, s.ana(), UUID.randomUUID().toString()), 404, "Professional not found");
        String carlosOwn = body(call(post("/api/tenants/" + s.carlos().tenantId() + "/professionals"), s.carlos().token(),
                Map.of("name", "Zeca", "active", true, "serviceIds", List.of()))).get("id").asString();
        assertError(makeOwner(s, s.ana(), carlosOwn), 404, "Professional not found");   // de outro estabelecimento
        JsonNode before = body(call(get(s.base() + "/professionals"), s.ana().token(), null));
        assertThat(before.get(1).get("owner").asBoolean()).as("João, antes").isFalse();

        assertThat(makeOwner(s, s.ana(), s.joao()).getStatus()).isEqualTo(204);
        assertThat(roleOf(s.carlos(), s.ana().tenantId())).isEqualTo("OWNER");
        JsonNode after = body(call(get(s.base() + "/professionals"), s.carlos().token(), null));
        assertThat(after.get(1).get("owner").asBoolean()).as("João").isTrue();
        assertThat(after.get(1).get("self").asBoolean()).isTrue();
        assertThat(after.get(0).get("owner").asBoolean()).as("Beto, sem conta").isFalse();
        assertThat(call(get(s.base() + "/audit"), s.carlos().token(), null).getStatus()).as("agora lê o log do dono").isEqualTo(200);
        assertThat(audited(s, "team.owner_added")).isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE action = 'team.owner_added' AND target_id = ?::uuid",
                s.carlos().userId())).as("o alvo é a conta promovida").isEqualTo(1);

        assertThat(makeOwner(s, s.ana(), s.joao()).getStatus()).as("já dono").isEqualTo(204);
        assertThat(audited(s, "team.owner_added")).as("nada mudou, nada auditado").isEqualTo(1);
        assertError(call(delete(s.base() + "/professionals/" + s.joao() + "/account"), s.ana().token(), null), 409,
                Team.OWNER_ACCOUNT);
    }

    @Test
    @DisplayName("Transferir: o dono antigo sai depois de tornar outro dono; o último dono não sai nem deixa de ser dono (409)")
    void transfer() throws Exception {
        Shop s = shop();
        assertError(leave(s, s.ana()), 409, Team.LAST_OWNER);
        assertError(stepDown(s, s.ana()), 409, Team.LAST_OWNER);
        assertThat(makeOwner(s, s.ana(), s.joao()).getStatus()).isEqualTo(204);

        assertThat(leave(s, s.ana()).getStatus()).isEqualTo(204);
        assertThat(roleOf(s.ana(), s.ana().tenantId())).as("Ana não participa mais").isNull();
        assertError(call(get(s.base() + "/profile"), s.ana().token(), null), 404, TenantAccess.NOT_FOUND);
        assertThat(audited(s, "team.member_left")).isEqualTo(1);
        assertThat(roleOf(s.carlos(), s.ana().tenantId())).isEqualTo("OWNER");
        assertError(leave(s, s.carlos()), 409, Team.LAST_OWNER);
        assertError(stepDown(s, s.carlos()), 409, Team.LAST_OWNER);
        assertError(leave(s, s.ana()), 404, TenantAccess.NOT_FOUND);
    }

    @Test
    @DisplayName("Deixar de ser dono: continua na equipe como profissional, perde o que é só do dono; profissional não 'deixa' (403)")
    void stepDownKeepsMembership() throws Exception {
        Shop s = shop();
        assertError(stepDown(s, s.carlos()), 403, TenantAccess.OWNERS_ONLY);
        assertThat(makeOwner(s, s.ana(), s.joao()).getStatus()).isEqualTo(204);
        assertThat(stepDown(s, s.ana()).getStatus()).isEqualTo(204);
        assertThat(roleOf(s.ana(), s.ana().tenantId())).isEqualTo("PROFESSIONAL");
        assertError(call(get(s.base() + "/audit"), s.ana().token(), null), 403, TenantAccess.OWNERS_ONLY);
        assertThat(audited(s, "team.owner_stepped_down")).isEqualTo(1);
        assertError(stepDown(s, s.carlos()), 409, Team.LAST_OWNER);
    }

    @Test
    @DisplayName("Profissional sai da equipe: perde o acesso; o profissional e os vínculos ficam no cadastro; pode voltar por convite")
    void professionalLeaves() throws Exception {
        Shop s = shop();
        assertThat(leave(s, s.carlos()).getStatus()).isEqualTo(204);
        assertError(call(get(s.base() + "/professionals"), s.carlos().token(), null), 404, TenantAccess.NOT_FOUND);
        assertThat(roleOf(s.carlos(), s.ana().tenantId())).isNull();
        JsonNode joao = body(call(get(s.base() + "/professionals"), s.ana().token(), null)).get(1);
        assertThat(joao.get("name").asString()).isEqualTo("João");
        assertThat(joao.get("hasAccount").asBoolean()).isFalse();
        assertThat(audited(s, "team.member_left")).isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE action = 'team.member_left' AND actor_id = ?::uuid AND target_id = ?::uuid",
                s.carlos().userId(), s.carlos().userId())).isEqualTo(1);
        assertError(leave(s, s.carlos()), 404, TenantAccess.NOT_FOUND);
        Session stranger = register();
        assertError(leave(s, stranger), 404, TenantAccess.NOT_FOUND);
    }

    @Test
    @DisplayName("Dois donos saindo ao mesmo tempo: quem chega depois espera a trava, vê a saída do outro e recebe 409")
    void concurrentLeaves() throws Exception {
        Shop s = shop();
        assertThat(makeOwner(s, s.ana(), s.joao()).getStatus()).isEqualTo(204);
        var pool = Executors.newSingleThreadExecutor();
        try (var other = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), "agendai_owner", "owner-test")) {
            other.setAutoCommit(false);
            try (var st = other.prepareStatement("DELETE FROM memberships WHERE tenant_id = ?::uuid AND user_id = ?::uuid")) {
                st.setString(1, s.ana().tenantId());
                st.setString(2, s.carlos().userId());
                assertThat(st.executeUpdate()).as("Carlos saindo, ainda sem commit (o gatilho já pegou a trava)").isEqualTo(1);
            }
            Future<MockHttpServletResponse> anaLeave = pool.submit(() -> leave(s, s.ana()));
            Thread.sleep(700);
            assertThat(anaLeave.isDone()).as("Ana espera a trava").isFalse();
            other.commit();
            MockHttpServletResponse r = anaLeave.get(30, java.util.concurrent.TimeUnit.SECONDS);
            assertError(r, 409, Team.LAST_OWNER);   // a checagem da aplicação depois da trava, não o gatilho
        } finally {
            pool.shutdown();
        }
        assertThat(ownerCount("SELECT count(*) FROM memberships WHERE tenant_id = ?::uuid AND role = 'OWNER'", s.ana().tenantId())).isEqualTo(1);
    }

    @Test
    @DisplayName("O gatilho do banco também serializa: duas saídas sem a checagem da aplicação não deixam o estabelecimento sem dono")
    void triggerSerializes() throws Exception {
        Shop s = shop();
        assertThat(makeOwner(s, s.ana(), s.joao()).getStatus()).isEqualTo(204);
        var pool = Executors.newSingleThreadExecutor();
        String sql = "DELETE FROM memberships WHERE tenant_id = ?::uuid AND user_id = ?::uuid";
        try (var first = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), "agendai_owner", "owner-test");
             var second = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), "agendai_owner", "owner-test")) {
            first.setAutoCommit(false);
            second.setAutoCommit(false);
            try (var st = first.prepareStatement(sql)) {
                st.setString(1, s.ana().tenantId());
                st.setString(2, s.carlos().userId());
                st.executeUpdate();
            }
            Future<String> late = pool.submit(() -> {
                try (var st = second.prepareStatement(sql)) {
                    st.setString(1, s.ana().tenantId());
                    st.setString(2, s.ana().userId());
                    st.executeUpdate();
                    return "apagou";
                } catch (java.sql.SQLException e) {
                    second.rollback();
                    return e.getSQLState();
                }
            });
            Thread.sleep(500);
            assertThat(late.isDone()).as("a segunda saída espera a trava do gatilho").isFalse();
            first.commit();
            assertThat(late.get(30, java.util.concurrent.TimeUnit.SECONDS)).isEqualTo("23514");
        } finally {
            pool.shutdown();
        }
    }

    /** Apaga a conta como dono das tabelas: "apagou" ou o SQLState da recusa. */
    String deleteUser(String userId) throws Exception {
        try (var c = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), "agendai_owner", "owner-test");
             var st = c.prepareStatement("DELETE FROM users WHERE id = ?::uuid")) {
            st.setString(1, userId);
            st.executeUpdate();
            return "apagou";
        } catch (java.sql.SQLException e) {
            return e.getSQLState();
        }
    }

    @Test
    @DisplayName("No banco (sem o guard): cada um apaga só a própria participação; um dono não derruba o outro; o último dono não sai nem vira profissional, nem apagando a conta")
    void databaseRules() throws Exception {
        Shop s = shop();
        UUID tenant = UUID.fromString(s.ana().tenantId());
        int othersRow = tx.execute(st -> {
            db.actAs(UUID.fromString(s.carlos().userId()));
            db.enterTenant(tenant);
            return em.createNativeQuery("DELETE FROM memberships WHERE tenant_id = ?1 AND user_id <> ?2")
                    .setParameter(1, tenant).setParameter(2, UUID.fromString(s.carlos().userId())).executeUpdate();
        });
        assertThat(othersRow).as("o profissional não apaga a participação dos outros").isZero();
        for (String sql : List.of("DELETE FROM memberships WHERE tenant_id = ?1 AND user_id = ?2",
                "UPDATE memberships SET role = 'PROFESSIONAL' WHERE tenant_id = ?1 AND user_id = ?2")) {
            Object outcome = tx.execute(st -> {
                try {
                    db.actAs(UUID.fromString(s.ana().userId()));
                    db.enterTenant(tenant);
                    em.createNativeQuery(sql).setParameter(1, tenant).setParameter(2, UUID.fromString(s.ana().userId())).executeUpdate();
                    return "gravou";
                } catch (RuntimeException e) {
                    st.setRollbackOnly();
                    return "recusado";
                }
            });
            assertThat(outcome).as(sql).isEqualTo("recusado");
        }
        assertThat(ownerCount("SELECT count(*) FROM memberships WHERE tenant_id = ?::uuid AND role = 'OWNER'", s.ana().tenantId())).isEqualTo(1);
        assertThat(deleteUser(s.ana().userId())).as("apagar a conta do único dono, em cascata").isEqualTo("23514");

        assertThat(makeOwner(s, s.ana(), s.joao()).getStatus()).isEqualTo(204);
        int[] againstAna = tx.execute(st -> {
            db.actAs(UUID.fromString(s.carlos().userId()));
            db.enterTenant(tenant);
            UUID ana = UUID.fromString(s.ana().userId());
            return new int[]{
                    em.createNativeQuery("UPDATE memberships SET role = 'PROFESSIONAL' WHERE tenant_id = ?1 AND user_id = ?2")
                            .setParameter(1, tenant).setParameter(2, ana).executeUpdate(),
                    em.createNativeQuery("DELETE FROM memberships WHERE tenant_id = ?1 AND user_id = ?2")
                            .setParameter(1, tenant).setParameter(2, ana).executeUpdate()};
        });
        assertThat(againstAna).as("um dono não rebaixa nem tira o outro, nem sem o guard").containsExactly(0, 0);
        assertThat(roleOf(s.ana(), s.ana().tenantId())).isEqualTo("OWNER");
        assertThat(deleteUser(s.ana().userId())).as("com outro dono, a conta sai").isEqualTo("apagou");
        assertThat(roleOf(s.carlos(), s.ana().tenantId())).isEqualTo("OWNER");
        ownerSql("DELETE FROM tenants WHERE id = ?::uuid", s.ana().tenantId());   // apagar o estabelecimento inteiro passa
        assertThat(ownerCount("SELECT count(*) FROM memberships WHERE tenant_id = ?::uuid", s.ana().tenantId())).isZero();
    }
}

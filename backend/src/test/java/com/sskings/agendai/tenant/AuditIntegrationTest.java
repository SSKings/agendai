package com.sskings.agendai.tenant;

import com.sskings.agendai.db.AuditRetention;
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

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** RLS por papel e log de auditoria (3.5f, V20, docs/seguranca.md). */
class AuditIntegrationTest extends IntegrationTest {

    @Autowired TransactionTemplate tx;
    @Autowired DbSession db;
    @Autowired AuditRetention retention;
    @PersistenceContext EntityManager em;

    private List<String> actions(JsonNode log) {
        List<String> out = new ArrayList<>();
        log.forEach(e -> out.add(e.get("action").asString()));
        return out;
    }

    @Test
    @DisplayName("Ações sensíveis entram no log do estabelecimento (só ids, códigos e a rede truncada); só o dono lê")
    void ownerReadsLog() throws Exception {
        Session ana = register();
        String base = "/api/tenants/" + ana.tenantId();
        String slug = body(call(get(base + "/profile"), ana.token(), null)).get("slug").asString();
        call(put(base + "/policy"), ana.token(), Map.of("minNoticeMinutes", 120, "cancelUntilHours", 2, "bookingWindowDays", 30), "203.0.113.9");
        call(put(base + "/profile"), ana.token(), Map.of("name", "Ateliê", "slug", slug + "-novo", "timeZone", "America/Manaus"), "203.0.113.9");
        MockHttpServletResponse r = call(get(base + "/audit"), ana.token(), null);
        assertThat(r.getStatus()).isEqualTo(200);
        JsonNode log = body(r);
        // as duas da mesma transação têm o mesmo instante (now() do banco): a ordem entre elas não é garantida
        assertThat(actions(log).subList(0, 2)).containsExactlyInAnyOrder("tenant.profile_changed", "tenant.slug_changed");
        assertThat(actions(log).get(2)).isEqualTo("tenant.policy_changed");
        assertThat(log.get(0).get("actorId").asString()).isEqualTo(ana.userId());
        assertThat(log.get(0).get("network").asString()).isEqualTo("203.0.113.x");
        assertThat(r.getContentAsString()).as("nada pessoal").doesNotContain(ana.email()).doesNotContain("Ateliê").doesNotContain("203.0.113.9");

        Session bia = register();
        addMember(ana.tenantId(), bia.userId(), "PROFESSIONAL");
        assertThat(call(get(base + "/audit"), bia.token(), null).getStatus()).as("profissional").isEqualTo(403);
        assertThat(call(get(base + "/audit"), register().token(), null).getStatus()).as("outro estabelecimento").isEqualTo(404);
    }

    @Test
    @DisplayName("A API não lê nem altera a tabela do log (só pelas funções); só o dono lê pela função; ações da conta ficam sem estabelecimento")
    void tableIsClosed() throws Exception {
        Session ana = register();
        call(put("/api/me/name"), ana.token(), Map.of("name", "Ana Lima"));
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE actor_id = ?::uuid AND action = 'account.name_changed' AND tenant_id IS NULL",
                ana.userId())).isEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE actor_id = ?::uuid AND action = 'account.signup_confirmed'",
                ana.userId())).as("confirmação pelo link: o ator é a conta do link").isEqualTo(1);
        Session bia = register();
        addMember(ana.tenantId(), bia.userId(), "PROFESSIONAL");
        UUID tenant = UUID.fromString(ana.tenantId());
        Object denied = tx.execute(s -> {
            try {
                em.createNativeQuery("SELECT count(*) FROM audit_log").getSingleResult();
                return "leu";
            } catch (RuntimeException e) {
                s.setRollbackOnly();
                return "negado";
            }
        });
        assertThat(denied).isEqualTo("negado");
        List<?> asPro = tx.execute(s -> {
            db.actAs(UUID.fromString(bia.userId()));
            db.enterTenant(tenant);
            return em.createNativeQuery("SELECT * FROM audit_recent(50)").getResultList();
        });
        assertThat(asPro).as("a função não devolve nada a quem não é dono").isEmpty();
        Object other = tx.execute(s -> {
            try {
                db.actAs(UUID.fromString(ana.userId()));
                em.createNativeQuery("SELECT audit_write('tenant.forjada', CAST(?1 AS uuid), NULL, NULL, NULL)")
                        .setParameter(1, ana.tenantId()).getSingleResult();
                return "gravou";
            } catch (RuntimeException e) {
                s.setRollbackOnly();
                return "recusado";
            }
        });
        assertThat(other).as("estabelecimento diferente do da transação").isEqualTo("recusado");
    }

    @Test
    @DisplayName("RLS por papel: sem o guard, o profissional não altera o estabelecimento nem a equipe (o banco barra); o dono altera")
    void rlsByRole() throws Exception {
        Session ana = register();
        Session bia = register();
        addMember(ana.tenantId(), bia.userId(), "PROFESSIONAL");
        UUID tenant = UUID.fromString(ana.tenantId());
        int[] asPro = tx.execute(s -> {
            db.actAs(UUID.fromString(bia.userId()));
            db.enterTenant(tenant);
            return new int[]{
                    em.createNativeQuery("UPDATE tenants SET name = 'Tomado' WHERE id = ?1").setParameter(1, tenant).executeUpdate(),
                    em.createNativeQuery("DELETE FROM memberships WHERE tenant_id = ?1 AND role = 'OWNER'").setParameter(1, tenant).executeUpdate(),
                    em.createNativeQuery("UPDATE memberships SET role = 'OWNER' WHERE tenant_id = ?1").setParameter(1, tenant).executeUpdate()};
        });
        assertThat(asPro).containsExactly(0, 0, 0);
        Object alias = tx.execute(s -> {
            try {
                db.actAs(UUID.fromString(bia.userId()));
                db.enterTenant(tenant);
                em.createNativeQuery("INSERT INTO tenant_slug_aliases (slug, tenant_id, created_at) VALUES ('apelido-pro', ?1, now())")
                        .setParameter(1, tenant).executeUpdate();
                return "gravou";
            } catch (RuntimeException e) {
                s.setRollbackOnly();
                return "recusado";
            }
        });
        assertThat(alias).isEqualTo("recusado");
        int asOwner = tx.execute(s -> {
            db.actAs(UUID.fromString(ana.userId()));
            db.enterTenant(tenant);
            return em.createNativeQuery("UPDATE tenants SET name = 'Ateliê' WHERE id = ?1").setParameter(1, tenant).executeUpdate();
        });
        assertThat(asOwner).isEqualTo(1);
    }

    @Test
    @DisplayName("Retenção: o worker apaga o que passou de 180 dias e nada mais novo, uma instância por vez")
    void retention() throws Exception {
        Session ana = register();
        UUID oldId = UUID.randomUUID();
        UUID recentId = UUID.randomUUID();
        ownerSql("INSERT INTO audit_log (id, tenant_id, actor_id, action, created_at) VALUES (?, ?::uuid, NULL, 'tenant.teste', ?)",
                oldId, ana.tenantId(), Timestamp.from(Instant.now().minusSeconds(181L * 86400)));
        ownerSql("INSERT INTO audit_log (id, tenant_id, actor_id, action, created_at) VALUES (?, ?::uuid, NULL, 'tenant.teste', ?)",
                recentId, ana.tenantId(), Timestamp.from(Instant.now().minusSeconds(179L * 86400)));
        clock.set(Instant.now().plusSeconds(400L * 86400));   // o relógio da aplicação adiantado não apaga o recente
        assertThat(retention.run()).isGreaterThanOrEqualTo(1);
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE id = ?", oldId)).isZero();
        assertThat(ownerCount("SELECT count(*) FROM audit_log WHERE id = ?", recentId)).as("piso do banco: 180 dias").isEqualTo(1);
    }

    @Test
    @DisplayName("O log do dono mostra só o estabelecimento dele: nem as ações da conta, nem as de outro estabelecimento; o profissional não apaga link antigo")
    void ownerSeesOnlyTenant() throws Exception {
        Session ana = register();
        Session eve = register();
        call(put("/api/me/name"), ana.token(), Map.of("name", "Ana Lima"));
        call(put("/api/tenants/" + eve.tenantId() + "/policy"), eve.token(), Map.of("minNoticeMinutes", 60, "cancelUntilHours", 2, "bookingWindowDays", 30));
        assertThat(body(call(get("/api/tenants/" + ana.tenantId() + "/audit"), ana.token(), null))).isEmpty();

        Session bia = register();
        addMember(ana.tenantId(), bia.userId(), "PROFESSIONAL");
        ownerSql("INSERT INTO tenant_slug_aliases (slug, tenant_id, created_at) VALUES (?, ?::uuid, now())", "apelido-" + UUID.randomUUID().toString().substring(0, 8), ana.tenantId());
        UUID tenant = UUID.fromString(ana.tenantId());
        int removed = tx.execute(s -> {
            db.actAs(UUID.fromString(bia.userId()));
            db.enterTenant(tenant);
            return em.createNativeQuery("DELETE FROM tenant_slug_aliases WHERE tenant_id = ?1").setParameter(1, tenant).executeUpdate();
        });
        assertThat(removed).isZero();
    }
}

package com.sskings.agendai.catalog;

import com.sskings.agendai.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** A limpeza dos convites (3.5h1, V25 invites_purge): usados, revogados ou vencidos há 30 dias saem; o resto fica. */
class InvitesCleanupIntegrationTest extends IntegrationTest {

    @Autowired InvitesCleanup cleanup;

    @Test
    @DisplayName("Sai o convite terminado há mais de 30 dias (usado, revogado ou vencido); fica o de 29 dias e o que vale")
    void purges() throws Exception {
        Session ana = register();
        String pro = body(call(post("/api/tenants/" + ana.tenantId() + "/professionals"), ana.token(),
                Map.of("name", "João", "active", true, "serviceIds", List.of()))).get("id").asString();
        // datas pelo relógio da aplicação (o banco usa LEAST(relógio, now()) e o relógio de teste fica no passado)
        String t = clock.instant().toString();
        ownerSql("INSERT INTO invites (id, tenant_id, professional_id, token_hash, created_by, created_at, expires_at, used_at, revoked_at) "
                + "SELECT gen_random_uuid(), ?::uuid, ?::uuid, md5(k), ?::uuid, c - interval '40 days', c + e, c + u, c + r FROM (VALUES "
                + "('usado', interval '0 days', interval '-35 days', NULL::interval), "
                + "('revogado', interval '0 days', NULL, interval '-31 days'), "
                + "('vencido', interval '-31 days', NULL, NULL), "
                + "('revogado29', interval '0 days', NULL, interval '-29 days'), "
                + "('valendo', interval '3 days', NULL, NULL)) v(k, e, u, r), (SELECT CAST(? AS timestamptz) AS c) now_",
                ana.tenantId(), pro, ana.userId(), t);

        assertThat(cleanup.run()).isGreaterThanOrEqualTo(3);
        for (String gone : List.of("usado", "revogado", "vencido")) {
            assertThat(ownerCount("SELECT count(*) FROM invites WHERE token_hash = md5(?)", gone)).as(gone).isZero();
        }
        for (String kept : List.of("revogado29", "valendo")) {
            assertThat(ownerCount("SELECT count(*) FROM invites WHERE token_hash = md5(?)", kept)).as(kept).isEqualTo(1);
        }
        ownerSql("INSERT INTO invites (id, tenant_id, professional_id, token_hash, created_by, created_at, expires_at, revoked_at) "
                + "VALUES (gen_random_uuid(), ?::uuid, ?::uuid, md5('agora29'), ?::uuid, now() - interval '40 days', now(), now() - interval '29 days')",
                ana.tenantId(), pro, ana.userId());
        ownerCount("SELECT invites_purge(now() + interval '60 days', 10)");
        assertThat(ownerCount("SELECT count(*) FROM invites WHERE token_hash = md5('agora29')"))
                .as("o relógio de quem chama não adianta: 29 dias no relógio do banco").isEqualTo(1);
    }
}

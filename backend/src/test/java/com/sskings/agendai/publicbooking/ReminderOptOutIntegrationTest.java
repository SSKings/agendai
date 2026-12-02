package com.sskings.agendai.publicbooking;

import com.sskings.agendai.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Descadastro dos lembretes pela página pública (V14): o link do e-mail, e só ele, liga e desliga. */
class ReminderOptOutIntegrationTest extends IntegrationTest {

    record Shop(String tenantId, String slug, String name) {}

    Shop shop() throws Exception {
        String name = "Barbearia " + UUID.randomUUID().toString().substring(0, 8);
        Session ana = register("Ana Souza", email(), name);
        String slug = body(call(get("/api/me"), ana.token(), null)).get("tenants").get(0).get("slug").asString();
        return new Shop(ana.tenantId(), slug, name);
    }

    /** O link que o worker gera para o lembrete (V14), como o dono o chamaria. */
    String link(Shop s, String to) throws Exception {
        String[] token = new String[1];
        try (var c = java.sql.DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             var ps = c.prepareStatement("SELECT reminder_link(?::uuid, ?)")) {
            ps.setString(1, s.tenantId());
            ps.setString(2, to);
            try (var rs = ps.executeQuery()) {
                rs.next();
                token[0] = rs.getString(1);
            }
        }
        return token[0];
    }

    MockHttpServletResponse set(Shop s, String token, boolean out) throws Exception {
        return call(post("/api/public/" + s.slug() + "/reminders/" + (out ? "opt-out" : "opt-in")), null,
                token == null ? Map.of() : Map.of("token", token));
    }

    long optedOut(Shop s, String email) throws Exception {
        return ownerCount("SELECT count(*) FROM reminder_opt_outs WHERE tenant_id = ?::uuid AND address_hash = reminder_address_hash(?)",
                s.tenantId(), email);
    }

    @Test
    @DisplayName("Descadastra e desfaz pelo link; repetir não muda nada; a resposta só traz o nome do estabelecimento")
    void optOutAndBack() throws Exception {
        Shop s = shop();
        String to = email();
        String token = link(s, to);
        assertThat(token).matches("[0-9a-f]{64}");
        MockHttpServletResponse out = set(s, token, true);
        assertThat(out.getStatus()).as(out.getContentAsString()).isEqualTo(200);
        assertThat(body(out).get("businessName").asString()).isEqualTo(s.name());
        assertThat(body(out).get("optedOut").asBoolean()).isTrue();
        assertThat(out.getContentAsString()).doesNotContain(to).doesNotContain("@");
        assertThat(optedOut(s, to.toUpperCase())).as("a caixa do e-mail não importa").isEqualTo(1);
        assertThat(set(s, token, true).getStatus()).as("de novo: sem erro").isEqualTo(200);
        assertThat(optedOut(s, to)).isEqualTo(1);
        MockHttpServletResponse back = set(s, token, false);
        assertThat(back.getStatus()).isEqualTo(200);
        assertThat(body(back).get("optedOut").asBoolean()).isFalse();
        assertThat(optedOut(s, to)).isZero();
        assertThat(set(s, token, false).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("Link desconhecido, de outro estabelecimento ou vencido (90 dias): 404 igual, e nada muda")
    void invalidLinks() throws Exception {
        Shop s = shop();
        Shop other = shop();
        String to = email();
        String token = link(s, to);
        MockHttpServletResponse unknown = set(s, "f".repeat(64), true);
        MockHttpServletResponse foreign = set(other, token, true);
        assertThat(unknown.getStatus()).isEqualTo(404);
        assertThat(unknown.getContentAsString()).contains("Link not found");
        assertThat(foreign.getStatus()).isEqualTo(404);
        assertThat(foreign.getContentAsString()).as("de outro estabelecimento: a mesma resposta").isEqualTo(unknown.getContentAsString());
        assertThat(call(post("/api/public/nao-existe/reminders/opt-out"), null, Map.of("token", token)).getStatus())
                .as("estabelecimento inexistente: o guard da página").isEqualTo(404);
        assertThat(call(post("/api/public/Nao_Valido/reminders/opt-out"), null, Map.of("token", token)).getStatus())
                .as("link fora do formato: o guard nem consulta").isEqualTo(404);
        ownerSql("UPDATE reminder_links SET created_at = now() - interval '89 days' WHERE tenant_id = ?::uuid", s.tenantId());
        assertThat(set(s, token, false).getStatus()).as("89 dias: ainda vale").isEqualTo(200);
        ownerSql("UPDATE reminder_links SET created_at = now() - interval '91 days' WHERE tenant_id = ?::uuid", s.tenantId());
        MockHttpServletResponse expired = set(s, token, true);
        assertThat(expired.getStatus()).as("vencido").isEqualTo(404);
        assertThat(expired.getContentAsString()).isEqualTo(unknown.getContentAsString());
        assertThat(optedOut(s, to) + optedOut(other, to)).isZero();
    }

    @Test
    @DisplayName("Token ausente, em branco ou comprido demais: 400, sem chegar ao banco")
    void badRequests() throws Exception {
        Shop s = shop();
        assertThat(set(s, null, true).getStatus()).isEqualTo(400);
        assertThat(set(s, " ", true).getStatus()).isEqualTo(400);
        assertThat(set(s, "a".repeat(65), false).getStatus()).isEqualTo(400);
    }

    @Test
    @DisplayName("O link só nasce com estabelecimento e e-mail; a limpeza leva os vencidos (90 dias) e deixa os novos")
    void linkGuardsAndPurge() throws Exception {
        Shop s = shop();
        for (String bad : new String[]{"SELECT reminder_link(NULL, 'a@b.c')", "SELECT reminder_link(gen_random_uuid(), NULL)",
                "SELECT reminder_link(gen_random_uuid(), '  ')"}) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> ownerCount(bad)).as(bad).hasMessageContaining("sem estabelecimento ou e-mail");
        }
        String old = link(s, email());
        String fresh = link(s, email());
        ownerSql("UPDATE reminder_links SET created_at = now() - interval '91 days' WHERE token_hash = sha256(convert_to(?, 'UTF8'))", old);
        ownerCount("SELECT reminders_purge('infinity', 10000)");
        assertThat(ownerCount("SELECT count(*) FROM reminder_links WHERE token_hash = sha256(convert_to(?, 'UTF8'))", old)).isZero();
        assertThat(ownerCount("SELECT count(*) FROM reminder_links WHERE token_hash = sha256(convert_to(?, 'UTF8'))", fresh)).isEqualTo(1);
    }
}

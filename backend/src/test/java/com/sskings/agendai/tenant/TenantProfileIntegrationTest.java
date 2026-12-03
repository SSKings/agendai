package com.sskings.agendai.tenant;

import com.sskings.agendai.support.IntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Editar o estabelecimento (3.5e2): nome, link, fuso e contato; links antigos continuam e ninguém os toma. */
class TenantProfileIntegrationTest extends IntegrationTest {

    private String url(Session s) {
        return "/api/tenants/" + s.tenantId() + "/profile";
    }

    private Map<String, Object> profile(String name, String slug) {
        Map<String, Object> m = new HashMap<>();
        m.put("name", name);
        m.put("slug", slug);
        m.put("timeZone", "America/Manaus");
        m.put("contactPhone", "(92) 3333-4444");
        m.put("address", "R. das Flores, 10 — Centro");
        return m;
    }

    private MockHttpServletResponse save(Session s, Map<String, Object> body) throws Exception {
        return call(put(url(s)), s.token(), body);
    }

    private static String unique(String base) {
        return base + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    private void assertError(MockHttpServletResponse r, int status, String message) throws Exception {
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(status);
        assertThat(body(r).get("message").asString()).isEqualTo(message);
    }

    @Test
    @DisplayName("O dono edita nome, fuso e contato; a equipe vê; a página pública mostra o contato; outro estabelecimento: 404")
    void edit() throws Exception {
        Session ana = register();
        String slug = body(call(get(url(ana)), ana.token(), null)).get("slug").asString();
        MockHttpServletResponse r = save(ana, profile("  Ateliê da Ana  ", slug));
        assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(200);
        JsonNode p = body(r);
        assertThat(p.get("name").asString()).isEqualTo("Ateliê da Ana");
        assertThat(p.get("timeZone").asString()).isEqualTo("America/Manaus");
        assertThat(p.get("contactPhone").asString()).isEqualTo("9233334444");
        assertThat(p.get("address").asString()).isEqualTo("R. das Flores, 10 — Centro");

        JsonNode pub = body(call(get("/api/public/" + slug), null, null));
        assertThat(pub.get("name").asString()).isEqualTo("Ateliê da Ana");
        assertThat(pub.get("timeZone").asString()).isEqualTo("America/Manaus");
        assertThat(pub.get("contactPhone").asString()).isEqualTo("9233334444");

        Session bia = register();
        addMember(ana.tenantId(), bia.userId(), "PROFESSIONAL");
        assertThat(call(get(url(ana)), bia.token(), null).getStatus()).as("a equipe vê").isEqualTo(200);
        assertError(call(put(url(ana)), bia.token(), profile("Outro", slug)), 403, "Only owners can do this");
        Session eve = register();
        assertThat(call(get(url(ana)), eve.token(), null).getStatus()).isEqualTo(404);
        assertThat(call(put(url(ana)), eve.token(), profile("Tomado", slug)).getStatus()).isEqualTo(404);

        Map<String, Object> noContact = profile("Ateliê da Ana", slug);
        noContact.put("contactPhone", "          ");   // só espaços (passa no formato): vira "sem telefone"
        noContact.remove("address");
        JsonNode cleared = body(save(ana, noContact));
        assertThat(cleared.get("contactPhone").isNull()).as("contato apagado").isTrue();
        assertThat(cleared.get("address").isNull()).isTrue();
        Map<String, Object> blanks = profile("Ateliê da Ana", slug);
        blanks.remove("contactPhone");
        blanks.put("address", "   ");
        JsonNode none = body(save(ana, blanks));
        assertThat(none.get("contactPhone").isNull()).isTrue();
        assertThat(none.get("address").isNull()).as("endereço só com espaços: sem endereço").isTrue();
    }

    @Test
    @DisplayName("Validação: fuso desconhecido, telefone, link mal formado, nome com link e endereço com controle")
    void validation() throws Exception {
        Session ana = register();
        String slug = body(call(get(url(ana)), ana.token(), null)).get("slug").asString();
        Map<String, Object> zone = profile("Ateliê", slug);
        zone.put("timeZone", "Marte/Olympus");
        assertError(save(ana, zone), 400, TenantService.UNKNOWN_ZONE);
        zone.put("timeZone", "GMT+3");
        assertError(save(ana, zone), 400, TenantService.UNKNOWN_ZONE);
        zone.put("timeZone", "Europe/Lisbon");
        assertError(save(ana, zone), 400, TenantService.UNKNOWN_ZONE);   // existe, mas fora da lista do Brasil
        Map<String, Object> phone = profile("Ateliê", slug);
        phone.put("contactPhone", "+55 (11) 98765-4321-0000");
        assertError(save(ana, phone), 400, TenantService.INVALID_PHONE);
        phone.put("contactPhone", "(11) 3333-444 ");   // 9 dígitos
        assertError(save(ana, phone), 400, TenantService.INVALID_PHONE);
        phone.put("contactPhone", "+55 11 98765-4321");   // 13 dígitos: o máximo
        assertThat(body(save(ana, phone)).get("contactPhone").asString()).isEqualTo("5511987654321");
        for (String bad : new String[]{"Ateliê", "atelie--ana", "-atelie", "atelie_ana"}) {
            assertError(save(ana, profile("Ateliê", bad)), 400, "Validation failed");
        }
        assertError(save(ana, profile("Ateliê em golpe.com", slug)), 400, "Validation failed");
        Map<String, Object> address = profile("Ateliê", slug);
        address.put("address", "Rua\nfalsa");
        assertError(save(ana, address), 400, "Validation failed");
    }

    @Test
    @DisplayName("Trocar o link: o antigo continua levando ao estabelecimento e ninguém o toma; voltar a um antigo vale; até 3 antigos")
    void changeSlug() throws Exception {
        Session ana = register();
        String original = body(call(get(url(ana)), ana.token(), null)).get("slug").asString();
        String second = unique("atelie");
        assertThat(save(ana, profile("Ateliê", second)).getStatus()).isEqualTo(200);
        assertThat(body(call(get("/api/public/" + original), null, null)).get("name").asString()).as("link antigo").isEqualTo("Ateliê");
        assertThat(body(call(get("/api/public/" + second), null, null)).get("name").asString()).isEqualTo("Ateliê");

        Session eve = register();
        String eveSlug = body(call(get(url(eve)), eve.token(), null)).get("slug").asString();
        assertError(save(eve, profile("Eve", original)), 409, TenantService.SLUG_TAKEN);
        assertError(save(eve, profile("Eve", second)), 409, TenantService.SLUG_TAKEN);
        assertThat(save(eve, profile("Eve", eveSlug)).getStatus()).as("o próprio, sem mudar").isEqualTo(200);

        assertThat(save(ana, profile("Ateliê", original)).getStatus()).as("voltar a um antigo próprio").isEqualTo(200);
        assertThat(body(call(get(url(ana)), ana.token(), null)).get("slug").asString()).isEqualTo(original);
        assertThat(body(call(get("/api/public/" + second), null, null)).get("name").asString()).as("o que saiu vira antigo").isEqualTo("Ateliê");
        assertThat(save(ana, profile("Ateliê", unique("a"))).getStatus()).isEqualTo(200);
        assertThat(save(ana, profile("Ateliê", unique("b"))).getStatus()).isEqualTo(200);
        String current = body(call(get(url(ana)), ana.token(), null)).get("slug").asString();
        assertError(save(ana, profile("Ateliê", unique("c"))), 409, TenantService.SLUG_LIMIT);
        assertThat(save(ana, profile("Ateliê", second)).getStatus()).as("com o teto cheio, voltar a um antigo próprio vale").isEqualTo(200);
        assertThat(body(call(get("/api/public/" + current), null, null)).get("name").asString()).isEqualTo("Ateliê");
    }
}

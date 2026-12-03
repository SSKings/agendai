package com.sskings.agendai.db;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/** O que a integração não alcança: fora de requisição (job) e os dois tipos de data que o driver pode devolver. */
class AuditTest {

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("Rede de origem: truncada dentro de uma requisição; fora dela (job), nenhuma")
    void network() {
        assertThat(Audit.network()).isNull();
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("198.51.100.23");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(req));
        assertThat(Audit.network()).isEqualTo("198.51.100.x");
        req.setRemoteAddr("evil.host.name");   // "evil.host.x": não é endereço
        assertThat(Audit.network()).as("o que não for endereço não vai ao banco (o CHECK desfaria a ação)").isNull();
    }

    @Test
    @DisplayName("Data do log: aceita OffsetDateTime e Instant")
    void instants() {
        Instant now = Instant.parse("2026-12-03T12:00:00Z");
        assertThat(Audit.toInstant(now)).isEqualTo(now);
        assertThat(Audit.toInstant(OffsetDateTime.ofInstant(now, ZoneOffset.ofHours(-3)))).isEqualTo(now);
    }
}

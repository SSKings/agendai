package com.sskings.agendai.notification;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OutboxReminderTest {

    @Test
    @DisplayName("Conteúdo do lembrete: com link de descadastro, o campo vai; sem, nem aparece (a função do banco aceita os dois)")
    void reminderPayload() {
        assertThat(Outbox.reminder("a@x.com", "S", "T", "https://a.app/x#t"))
                .containsOnly(java.util.Map.entry("to", "a@x.com"), java.util.Map.entry("subject", "S"),
                        java.util.Map.entry("text", "T"), java.util.Map.entry("unsubscribe", "https://a.app/x#t"))
                .doesNotContainKey("x");
        assertThat(Outbox.reminder("a@x.com", "S", "T", null)).containsOnlyKeys("to", "subject", "text");
    }
}

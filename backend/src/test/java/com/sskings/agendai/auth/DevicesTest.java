package com.sskings.agendai.auth;

import com.sskings.agendai.config.AgendaiProperties;
import com.sskings.agendai.support.MutableClock;
import com.sskings.agendai.user.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Aparelhos e avisos: o que a integração não alcança uma a uma. */
class DevicesTest {

    private final KnownDeviceRepository repo = mock(KnownDeviceRepository.class);
    private final AccountNotices notices = mock(AccountNotices.class);
    private final MutableClock clock = new MutableClock();
    private final Devices devices = new Devices(repo, notices, clock, new AgendaiProperties(null,
            new AgendaiProperties.Refresh(30, false), null, null, 0, null));

    @Test
    @DisplayName("Guarda só os 20 mais recentes: o 21º apaga o mais antigo; aviso só se pedido e se a conta já tinha aparelho")
    void keepsTwenty() {
        User ana = new User("Ana", "ana@x.com", "h", Instant.now());
        List<KnownDevice> twenty = new ArrayList<>();
        for (int i = 0; i < 20; i++) twenty.add(new KnownDevice(ana.getId(), "%064d".formatted(i), clock.instant()));
        when(repo.findByIdUserIdOrderByLastSeenDesc(ana.getId())).thenReturn(twenty);
        devices.recognize(ana, new Devices.Origin(null, "1.2.3.4", null), true);
        verify(repo).deleteAll(twenty.subList(19, 20));
        verify(notices).newDevice(any(), any(), any(), any());

        when(repo.findByIdUserIdOrderByLastSeenDesc(ana.getId())).thenReturn(twenty.subList(0, 19));
        devices.recognize(ana, new Devices.Origin(null, "1.2.3.4", null), false);
        verify(repo, org.mockito.Mockito.times(1)).deleteAll(any());
        verify(notices, org.mockito.Mockito.times(1)).newDevice(any(), any(), any(), any());

        when(repo.findByIdUserIdOrderByLastSeenDesc(ana.getId())).thenReturn(List.of());
        devices.recognize(ana, new Devices.Origin(null, "1.2.3.4", null), true);
        verify(notices, org.mockito.Mockito.times(1)).newDevice(any(), any(), any(), any());
        assertThat(devices.cookie("x")).doesNotContain("Secure").contains("HttpOnly");
    }

    @Test
    @DisplayName("Descrição do aparelho por lista fechada (nada do User-Agent cru) e rede sem o último número")
    void describeAndNetwork() {
        assertThat(AccountNotices.describe(null)).isEqualTo("navegador desconhecido no sistema desconhecido");
        assertThat(AccountNotices.describe("Mozilla/5.0 (Linux; Android 14) Chrome/131 Mobile Safari/537")).isEqualTo("Chrome no Android");
        assertThat(AccountNotices.describe("Mozilla/5.0 (iPhone; CPU iPhone OS 17) Version/17 Mobile Safari/604")).isEqualTo("Safari no iOS");
        assertThat(AccountNotices.describe("Mozilla/5.0 (iPad; CPU OS 17) Safari/604")).isEqualTo("Safari no iOS");
        assertThat(AccountNotices.describe("Mozilla/5.0 (Macintosh; Intel Mac OS X 14) Firefox/133")).isEqualTo("Firefox no macOS");
        assertThat(AccountNotices.describe("Mozilla/5.0 (X11; Linux x86_64) Chrome/131 Safari/537 Edg/131")).isEqualTo("Edge no Linux");
        assertThat(AccountNotices.describe("curl/8 <a href=golpe.com>")).isEqualTo("navegador desconhecido no sistema desconhecido");
        assertThat(AccountNotices.network("203.0.113.77")).isEqualTo("203.0.113.x");
        assertThat(AccountNotices.network("2001:db8:1:2::99")).isEqualTo("2001:0db8:0001:0002::/64");
        assertThat(AccountNotices.network("semponto")).isEqualTo("desconhecida");
        assertThat(AccountNotices.network(null)).isEqualTo("desconhecida");
        verify(notices, never()).locked(any(), any());
    }

    @Test
    @DisplayName("Aparelho conhecido: só atualiza o último acesso (é por ele que o mais antigo sai), sem aviso nem cookie novo")
    void knownUpdatesLastSeen() {
        User ana = new User("Ana", "ana@x.com", "h", clock.instant());
        String raw = com.sskings.agendai.common.Tokens.random();
        KnownDevice known = new KnownDevice(ana.getId(), com.sskings.agendai.common.Tokens.sha256(raw), clock.instant());
        when(repo.findById(new KnownDevice.Key(ana.getId(), com.sskings.agendai.common.Tokens.sha256(raw)))).thenReturn(java.util.Optional.of(known));
        clock.advance(java.time.Duration.ofDays(3));
        assertThat(devices.recognize(ana, new Devices.Origin(raw, "1.2.3.4", null), true)).isEqualTo(raw);
        assertThat(known.getLastSeen()).isEqualTo(clock.instant());
        verify(repo, never()).save(any());
        verify(notices, never()).newDevice(any(), any(), any(), any());
    }
}

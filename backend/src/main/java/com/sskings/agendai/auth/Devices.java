package com.sskings.agendai.auth;

import com.sskings.agendai.common.Tokens;
import com.sskings.agendai.config.AgendaiProperties;
import com.sskings.agendai.user.User;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Aparelhos conhecidos (3.5d): cada navegador que entra ganha um cookie próprio ({@value #COOKIE}, HttpOnly, Secure,
 * SameSite=Strict, só em /api/auth, 400 dias) com 256 bits aleatórios; no banco, só o SHA-256 por conta. Login de um
 * aparelho que a conta ainda não conhece → e-mail "novo acesso" ao dono (menos no primeiro aparelho da conta: a
 * confirmação do cadastro ou a primeira entrada depois desta versão não avisam ninguém de nada novo). Guarda os 20
 * mais recentes.
 */
@Component
class Devices {

    static final String COOKIE = "agendai_device";
    static final int KEEP = 20;
    static final Duration MAX_AGE = Duration.ofDays(400);

    private final KnownDeviceRepository devices;
    private final AccountNotices notices;
    private final Clock clock;
    private final boolean secure;

    Devices(KnownDeviceRepository devices, AccountNotices notices, Clock clock, AgendaiProperties props) {
        this.devices = devices;
        this.notices = notices;
        this.clock = clock;
        this.secure = props.refresh().secureCookie();
    }

    /** De onde veio o login (para o aviso): o cookie do aparelho, o IP e o User-Agent. */
    record Origin(String deviceCookie, String ip, String userAgent) {}

    /**
     * Reconhece (ou registra) o aparelho da conta e devolve o valor do cookie a gravar. {@code warn}: avisar se for
     * novo (o login avisa; a confirmação do cadastro, não).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    String recognize(User user, Origin origin, boolean warn) {
        Instant now = clock.instant();
        String raw = Tokens.wellFormed(origin.deviceCookie()) ? origin.deviceCookie() : Tokens.random();
        KnownDevice.Key key = new KnownDevice.Key(user.getId(), Tokens.sha256(raw));
        KnownDevice known = devices.findById(key).orElse(null);
        if (known != null) {
            known.setLastSeen(now);
            return raw;
        }
        List<KnownDevice> before = devices.findByIdUserIdOrderByLastSeenDesc(user.getId());
        devices.save(new KnownDevice(user.getId(), key.getDeviceHash(), now));
        if (before.size() >= KEEP) devices.deleteAll(before.subList(KEEP - 1, before.size()));
        if (warn && !before.isEmpty()) notices.newDevice(user, now, origin.ip(), origin.userAgent());
        return raw;
    }

    String cookie(String raw) {
        return ResponseCookie.from(COOKIE, raw).httpOnly(true).secure(secure).sameSite("Strict").path(RefreshCookie.PATH)
                .maxAge(MAX_AGE).build().toString();
    }
}

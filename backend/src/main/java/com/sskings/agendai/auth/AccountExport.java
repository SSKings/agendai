package com.sskings.agendai.auth;

import io.swagger.v3.oas.annotations.media.Schema;
import com.sskings.agendai.db.Audit;
import com.sskings.agendai.tenant.TenantService;
import com.sskings.agendai.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Exportar os dados da própria conta (3.5g2a, LGPD — acesso e portabilidade): cadastro, os estabelecimentos de que
 * participa e os aparelhos conhecidos (só as datas: a marca do aparelho é um hash que não identifica nada fora daqui).
 * Senha, versão do token e contadores de bloqueio ficam de fora (não são dados da pessoa, são da segurança da conta).
 * Os dados de cada estabelecimento saem pela exportação dele (dono).
 */
@Component
@RequiredArgsConstructor
public class AccountExport {

    /** Muda quando o formato do arquivo mudar de um jeito que quem o lê precise saber. */
    static final int FORMAT_VERSION = 1;

    public record ExportedAccount(UUID id, String name, String email, Instant createdAt, Instant emailVerifiedAt) {}

    public record ExportedDevice(Instant firstSeen, Instant lastSeen) {}

    /** Sessões (3.5h1): o rótulo do aparelho e as datas; as encerradas até a limpeza levar. */
    public record ExportedSession(String device, Instant createdAt, Instant lastUsedAt, @Schema(nullable = true) Instant revokedAt) {}

    public record AccountExportView(int formatVersion, Instant exportedAt, ExportedAccount account,
                                    List<TenantService.TenantView> businesses, List<ExportedDevice> devices,
                                    List<ExportedSession> sessions) {}

    private final TenantService tenants;
    private final KnownDeviceRepository devices;
    private final UserSessionRepository sessions;
    private final Audit audit;
    private final Clock clock;

    @Transactional
    public AccountExportView export(User u) {
        List<ExportedDevice> known = devices.findByIdUserIdOrderByLastSeenDesc(u.getId()).stream()
                .map(d -> new ExportedDevice(d.getFirstSeen(), d.getLastSeen())).toList();
        audit.record("account.exported", null, u.getId());
        // a conta logada sempre confirmou o e-mail (3.5b): emailVerifiedAt nunca é nulo aqui
        return new AccountExportView(FORMAT_VERSION, clock.instant(), new ExportedAccount(u.getId(), u.getName(), u.getEmail(), u.getCreatedAt(), u.getEmailVerifiedAt()),
                tenants.mine(u.getId()), known, sessions.findByUserIdOrderByCreatedAtDesc(u.getId()).stream()
                        .map(s -> new ExportedSession(s.getDevice(), s.getCreatedAt(), s.getLastUsedAt(), s.getRevokedAt())).toList());
    }
}

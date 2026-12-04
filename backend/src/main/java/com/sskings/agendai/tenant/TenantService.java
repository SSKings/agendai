package com.sskings.agendai.tenant;

import com.sskings.agendai.db.DbSession;
import com.sskings.agendai.user.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.sskings.agendai.common.ApiException;

import java.time.Clock;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class TenantService {

    static final String DEFAULT_ZONE = "America/Sao_Paulo";

    private final TenantRepository tenants;
    private final MembershipRepository memberships;
    private final TenantAccess access;
    private final SlugAliasRepository aliases;
    private final com.sskings.agendai.db.Audit audit;
    private final DbSession db;
    private final Clock clock;
    private final UpcomingBookings upcoming;

    /** {@code closingAt}: encerramento pedido — quando o estabelecimento será apagado (3.5g2b); nulo = aberto. */
    public record TenantView(UUID id, String name, String slug, String timeZone, Role role,
                             @io.swagger.v3.oas.annotations.media.Schema(nullable = true) java.time.Instant closingAt) {}

    /** Carência entre pedir o encerramento e apagar: dá para desistir e exportar os dados. */
    public static final java.time.Duration CLOSING_GRACE = java.time.Duration.ofDays(30);
    static final String CLOSING = "Business is closing";
    static final String UPCOMING = "Business has upcoming bookings";

    /**
     * Pode encerrar? Só o dono (403), não já encerrando (409), sem agendamento por acontecer (409 — cancele antes, o
     * que avisa os clientes). Pega a trava exclusiva do estabelecimento: quem está agendando termina antes e conta, e
     * nada muda até o fim da transação — {@link #scheduleClosure} vem depois, na mesma.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireClosable(UUID tenantId) {
        access.owner(tenantId);
        if (tenants.findById(tenantId).orElseThrow().getClosingAt() != null) throw ApiException.conflict(CLOSING);
        if (upcoming.any(tenantId, clock.instant())) throw ApiException.conflict(UPCOMING);
    }

    /**
     * Marca o encerramento (depois de {@link #requireClosable} e da senha, na mesma transação): a página sai do ar já e
     * o estabelecimento é apagado depois da carência. Devolve quando.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public java.time.Instant scheduleClosure(UUID tenantId) {
        access.owner(tenantId);   // de novo (reentrante): sem dono, nada marca o encerramento, venha de onde vier
        Tenant t = tenants.findById(tenantId).orElseThrow();
        t.closeAt(clock.instant().plus(CLOSING_GRACE));
        audit.record("tenant.closure_requested", tenantId, tenantId);
        return t.getClosingAt();
    }

    /** Desiste do encerramento (só o dono). Aberto: nada muda (false). */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean cancelClosure(UUID tenantId) {
        access.owner(tenantId);
        Tenant t = tenants.findById(tenantId).orElseThrow();
        if (t.getClosingAt() == null) return false;
        t.closeAt(null);
        audit.record("tenant.closure_cancelled", tenantId, tenantId);
        return true;
    }

    /**
     * Para quem vai agendar, dentro de uma transação que já passou por um guard: encerrando → 409. Pega a trava
     * compartilhada do estabelecimento antes de olhar — um encerramento simultâneo ou espera este agendamento (e o vê)
     * ou termina antes (e este o vê).
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireOpen(UUID tenantId) {
        db.shareTenant(tenantId);
        if (tenants.closingAtOf(tenantId).isPresent()) throw ApiException.conflict(CLOSING);
    }

    /** Política do estabelecimento para o cliente (a página pública e o link pessoal seguem; o painel, não). */
    public record Policy(
            @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Min(0) @jakarta.validation.constraints.Max(10080)
            Integer minNoticeMinutes,
            @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Min(0) @jakarta.validation.constraints.Max(720)
            Integer cancelUntilHours,
            @jakarta.validation.constraints.NotNull @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(180)
            Integer bookingWindowDays) {

        public java.time.Duration minNotice() {
            return java.time.Duration.ofMinutes(minNoticeMinutes);
        }

        public java.time.Duration cancelUntil() {
            return java.time.Duration.ofHours(cancelUntilHours);
        }
    }

    static final String FIVE_MINUTE_STEPS = "Times must be multiples of 5 minutes";
    static final String SLUG_TAKEN = "Link already in use";
    static final String SLUG_LIMIT = "Link change limit reached";
    static final String UNKNOWN_ZONE = "Unknown time zone";
    static final String INVALID_PHONE = "Invalid phone";
    static final int MAX_OLD_SLUGS = 3;

    /** Cadastro do estabelecimento (3.5e2): o que o dono edita e a página pública mostra. */
    public record Profile(String name, String slug, String timeZone,
                          @io.swagger.v3.oas.annotations.media.Schema(nullable = true) String contactPhone,
                          @io.swagger.v3.oas.annotations.media.Schema(nullable = true) String address) {}

    /**
     * Fusos aceitos: os do Brasil, numa lista fechada — um identificador que o navegador do cliente não conheça
     * derrubaria a página pública (o front formata as horas no fuso do estabelecimento).
     */
    public static final java.util.List<String> ZONES = java.util.List.of("America/Noronha", "America/Belem", "America/Fortaleza",
            "America/Recife", "America/Araguaina", "America/Maceio", "America/Bahia", "America/Sao_Paulo", "America/Campo_Grande",
            "America/Cuiaba", "America/Santarem", "America/Porto_Velho", "America/Boa_Vista", "America/Manaus", "America/Eirunepe",
            "America/Rio_Branco");

    public record ProfileInput(
            @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 100)
            @com.sskings.agendai.common.PlainText @com.sskings.agendai.common.NoLinks String name,
            @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 60)
            @jakarta.validation.constraints.Pattern(regexp = "^[a-z0-9]+(-[a-z0-9]+)*$", message = "must use lowercase letters, digits and single hyphens")
            String slug,
            @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 64) String timeZone,
            @jakarta.validation.constraints.Pattern(regexp = "[0-9 ()+.\\-]{10,25}") String contactPhone,
            @jakarta.validation.constraints.Size(max = 200) @com.sskings.agendai.common.PlainText String address) {}

    @Transactional(readOnly = true)
    public Profile profile(UUID tenantId) {
        access.member(tenantId);
        return profileOf(tenants.findById(tenantId).orElseThrow());
    }

    /**
     * Só o dono. Trocar o link guarda o antigo (até {@value #MAX_OLD_SLUGS}): os e-mails já mandados continuam
     * levando ao estabelecimento e ninguém mais toma o endereço. Voltar a um link antigo próprio é permitido. O fuso
     * precisa ser um dos do Brasil ({@link #ZONES}); o expediente continua na hora local.
     */
    @Transactional
    public Profile updateProfile(UUID tenantId, ProfileInput in) {
        access.owner(tenantId);
        if (!ZONES.contains(in.timeZone())) throw ApiException.badRequest(UNKNOWN_ZONE);
        String phone = in.contactPhone() == null || in.contactPhone().isBlank() ? null : in.contactPhone().replaceAll("[^0-9]", "");
        if (phone != null && (phone.length() < 10 || phone.length() > 13)) throw ApiException.badRequest(INVALID_PHONE);
        String address = in.address() == null || in.address().isBlank() ? null : com.sskings.agendai.common.Texts.clean(in.address());
        Tenant t = tenants.findById(tenantId).orElseThrow();
        if (!in.slug().equals(t.getSlug())) {
            moveSlug(t, in.slug());
            audit.record("tenant.slug_changed", tenantId, tenantId);
        }
        t.changeProfile(com.sskings.agendai.common.Texts.clean(in.name()), in.slug(), in.timeZone(), phone, address);
        audit.record("tenant.profile_changed", tenantId, tenantId);
        return profileOf(t);
    }

    private void moveSlug(Tenant t, String wanted) {
        SlugAlias own = aliases.findBySlugAndTenantId(wanted, t.getId()).orElse(null);
        if (own != null) {
            aliases.delete(own);
        } else {
            if (tenants.slugTaken(wanted)) throw ApiException.conflict(SLUG_TAKEN);
            if (aliases.countByTenantId(t.getId()) >= MAX_OLD_SLUGS) throw ApiException.conflict(SLUG_LIMIT);
        }
        aliases.save(new SlugAlias(t.getSlug(), t.getId(), clock.instant()));
    }

    /** Log de auditoria do estabelecimento (3.5f): só o dono; as 100 ações mais recentes. */
    @Transactional(readOnly = true)
    public List<AuditEntryView> audit(UUID tenantId) {
        access.ownerReading(tenantId);
        return audit.recent(100).stream().map(AuditEntryView::of).toList();
    }

    private static Profile profileOf(Tenant t) {
        return new Profile(t.getName(), t.getSlug(), t.getTimeZone(), t.getContactPhone(), t.getAddress());
    }

    @Transactional(readOnly = true)
    public Policy policy(UUID tenantId) {
        access.member(tenantId);
        return policyOf(tenantId);
    }

    @Transactional
    public Policy updatePolicy(UUID tenantId, Policy p) {
        access.owner(tenantId);
        if (p.minNoticeMinutes() % 5 != 0) throw ApiException.badRequest(FIVE_MINUTE_STEPS);
        tenants.findById(tenantId).orElseThrow().changePolicy(p.minNoticeMinutes(), p.cancelUntilHours(), p.bookingWindowDays());
        audit.record("tenant.policy_changed", tenantId, tenantId);
        return p;
    }

    /** Dentro de uma transação que já passou por um guard (painel ou página pública). */
    @Transactional(propagation = Propagation.MANDATORY)
    public Policy policyOf(UUID tenantId) {
        Tenant t = tenants.findById(tenantId).orElseThrow();   // depois do guard, o estabelecimento existe e é visível
        return new Policy(t.getMinNoticeMinutes(), t.getCancelUntilHours(), t.getBookingWindowDays());
    }

    /** No cadastro: o dono cria o estabelecimento dele. Link único entre todos ("-2", "-3"... se o nome já existir). */
    @Transactional(propagation = Propagation.MANDATORY)
    public Tenant createFor(User owner, String name) {
        db.actAs(owner.getId());                      // o RLS aceita a participação do próprio dono
        String base = Slugs.of(name);
        String slug = base;
        for (int n = 2; tenants.slugTaken(slug); n++) slug = base + "-" + n;
        Tenant t = tenants.save(new Tenant(name, slug, DEFAULT_ZONE, clock.instant()));
        memberships.save(new Membership(t.getId(), owner.getId(), Role.OWNER, clock.instant()));
        return t;
    }

    @Transactional(readOnly = true)
    public TenantView get(UUID id) {
        Membership m = access.member(id);
        Tenant t = tenants.findById(id).orElseThrow();
        return new TenantView(t.getId(), t.getName(), t.getSlug(), t.getTimeZone(), m.getRole(), t.getClosingAt());
    }

    /**
     * Fuso do estabelecimento, dentro de uma transação que já passou pelo guard. Não substitui o guard: o RLS de
     * {@code tenants} mostra todos os estabelecimentos de que o usuário participa.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public ZoneId zoneOf(UUID tenantId) {
        return ZoneId.of(tenants.timeZoneOf(tenantId).orElseThrow(() -> ApiException.notFound(TenantAccess.NOT_FOUND)));
    }

    /**
     * Quem ainda não é dono de nenhum estabelecimento cria o seu (conta confirmada pelo "esqueci a senha", cujo negócio
     * pendente foi descartado). Uma conta, um estabelecimento próprio: já dono → 409.
     */
    @Transactional
    public TenantView createOwn(User owner, String name) {
        if (memberships.ownsAny(owner.getId())) throw ApiException.conflict("Already owns a business");
        Tenant t = createFor(owner, name);
        return new TenantView(t.getId(), t.getName(), t.getSlug(), t.getTimeZone(), Role.OWNER, null);
    }

    /** Os estabelecimentos de quem está logado (o RLS já restringe às participações dele). */
    @Transactional(readOnly = true)
    public List<TenantView> mine(UUID userId) {
        return memberships.viewsOf(userId);
    }
}

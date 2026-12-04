package com.sskings.agendai.booking;

import com.sskings.agendai.booking.BookingDtos.BusinessBooking;
import com.sskings.agendai.booking.BookingDtos.BusinessExportView;
import com.sskings.agendai.booking.BookingDtos.ExportedCustomer;
import com.sskings.agendai.booking.BookingDtos.ExportedProfessional;
import com.sskings.agendai.catalog.CatalogService;
import com.sskings.agendai.db.Audit;
import com.sskings.agendai.schedule.ScheduleService;
import com.sskings.agendai.tenant.TenantAccess;
import com.sskings.agendai.tenant.TenantService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.ZoneId;
import java.util.List;

/**
 * Exportar o estabelecimento (3.5g2a, LGPD — portabilidade; e antes de encerrar): cadastro, política, catálogo, equipe
 * com o expediente, clientes e agendamentos. Só o dono. Nada de segredo (hash de código, link pessoal), nada da conta
 * de ninguém da equipe (e-mail, senha). Teto por lista; acima dele, os mais recentes e {@code truncated}.
 */
@Service
@RequiredArgsConstructor
public class BusinessExport {

    static final int MAX_ROWS = 20_000;
    /** Muda quando o formato do arquivo mudar de um jeito que quem o lê precise saber. */
    static final int FORMAT_VERSION = 1;

    private final TenantAccess access;
    private final TenantService tenants;
    private final CatalogService catalog;
    private final ScheduleService schedule;
    private final CustomerRepository customers;
    private final BookingRepository bookings;
    private final Audit audit;
    private final Clock clock;

    /**
     * REPEATABLE READ: as listas saem de uma foto só do banco (um agendamento criado no meio não aparece sem o
     * cliente dele). Grava a linha da auditoria: quem levou os dados do estabelecimento.
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public BusinessExportView export(java.util.UUID tenantId) {
        access.ownerReading(tenantId);   // leitura: sem a trava das escritas
        ZoneId zone = tenants.zoneOf(tenantId);
        List<ExportedProfessional> team = catalog.professionals(tenantId).stream()
                .map(p -> new ExportedProfessional(p.id(), p.name(), p.active(), p.serviceIds(),
                        schedule.workingHours(tenantId, p.id()).intervals()))
                .toList();
        List<Customer> people = customers.allOf(tenantId, Limit.of(MAX_ROWS + 1));   // um a mais: diz se cortou
        List<Booking> agenda = bookings.allOf(tenantId, Limit.of(MAX_ROWS + 1));
        audit.record("tenant.exported", tenantId, tenantId);
        return new BusinessExportView(FORMAT_VERSION, clock.instant(), tenants.profile(tenantId), tenants.policyOf(tenantId),
                catalog.services(tenantId), team,
                people.stream().limit(MAX_ROWS).map(c -> new ExportedCustomer(c.getId(), c.getName(), c.getPhone(), c.getEmail(),
                        c.getCreatedAt(), c.getAnonymizedAt())).toList(),
                people.size() > MAX_ROWS,
                agenda.stream().limit(MAX_ROWS).map(b -> new BusinessBooking(b.getId(), b.getStartsAt().atZone(zone).toOffsetDateTime(),
                        b.getEndsAt().atZone(zone).toOffsetDateTime(), b.getServiceId(), b.getProfessionalId(), b.getCustomerId(),
                        b.getStatus(), b.getSource(), b.getPriceCents(), b.getContactName(), b.getContactEmail(), b.getNote(),
                        b.getCreatedAt())).toList(),
                agenda.size() > MAX_ROWS);
    }
}

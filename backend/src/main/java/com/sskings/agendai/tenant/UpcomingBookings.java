package com.sskings.agendai.tenant;

import java.time.Instant;
import java.util.UUID;

/**
 * Porta do estabelecimento para saber se ainda há atendimento por acontecer (os agendamentos, módulo {@code booking}):
 * encerrar com cliente marcado deixaria alguém sem aviso. A dependência vai de {@code booking} para {@code tenant},
 * nunca o contrário (ADR-008). Chamada dentro de uma transação que já passou pelo guard.
 */
public interface UpcomingBookings {

    /** Algum agendamento pendente ou confirmado que ainda não começou. */
    boolean any(UUID tenantId, Instant now);
}

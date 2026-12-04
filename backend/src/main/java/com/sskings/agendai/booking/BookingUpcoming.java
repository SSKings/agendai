package com.sskings.agendai.booking;

import com.sskings.agendai.tenant.UpcomingBookings;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

/** Atendimento por acontecer, para o encerramento do estabelecimento (3.5g2b): pendente ou confirmado, ainda não começou. */
@Component
@RequiredArgsConstructor
class BookingUpcoming implements UpcomingBookings {

    private final BookingRepository bookings;

    @Override
    public boolean any(UUID tenantId, Instant now) {
        return bookings.anyUpcoming(tenantId, now);
    }
}

package com.sskings.agendai.tenant;

import com.sskings.agendai.db.Audit;

import java.time.Instant;
import java.util.UUID;

/** Uma linha do log de auditoria como o dono a vê (3.5f): só ids, o código da ação e a rede truncada. */
public record AuditEntryView(String action, UUID actorId, UUID targetId, String network, Instant createdAt) {
    static AuditEntryView of(Audit.Entry e) {
        return new AuditEntryView(e.action(), e.actorId(), e.targetId(), e.network(), e.createdAt());
    }
}

package com.sskings.agendai.booking;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Exportar tudo do estabelecimento (só o dono; 3.5g2a). */
@RestController
@RequiredArgsConstructor
public class BusinessExportController {

    private final BusinessExport export;

    @GetMapping("/api/tenants/{id}/export")
    public BookingDtos.BusinessExportView export(@PathVariable UUID id) {
        return export.export(id);
    }
}

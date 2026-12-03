package com.sskings.agendai.tenant;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class TenantController {

    private final TenantService service;

    /** O nome do estabelecimento novo (mesmas regras do cadastro). */
    public record CreateTenantRequest(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 100)
                                      @com.sskings.agendai.common.PlainText @com.sskings.agendai.common.NoLinks String businessName) {}

    /** Cria o estabelecimento de quem ainda não tem um próprio. */
    @org.springframework.web.bind.annotation.PostMapping("/api/tenants")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public TenantService.TenantView create(@jakarta.validation.Valid @org.springframework.web.bind.annotation.RequestBody CreateTenantRequest req) {
        return service.createOwn(com.sskings.agendai.security.CurrentUser.get(), com.sskings.agendai.common.Texts.clean(req.businessName()));
    }

    @GetMapping("/api/tenants/{id}")
    public TenantService.TenantView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @GetMapping("/api/tenants/{id}/profile")
    public TenantService.Profile profile(@PathVariable UUID id) {
        return service.profile(id);
    }

    @org.springframework.web.bind.annotation.PutMapping("/api/tenants/{id}/profile")
    public TenantService.Profile updateProfile(@PathVariable UUID id,
                                               @jakarta.validation.Valid @org.springframework.web.bind.annotation.RequestBody TenantService.ProfileInput body) {
        return service.updateProfile(id, body);
    }

    /** As ações sensíveis mais recentes do estabelecimento (só o dono): só ids, códigos e a rede truncada. */
    @GetMapping("/api/tenants/{id}/audit")
    public java.util.List<AuditEntryView> audit(@PathVariable UUID id) {
        return service.audit(id);
    }

    @GetMapping("/api/tenants/{id}/policy")
    public TenantService.Policy policy(@PathVariable UUID id) {
        return service.policy(id);
    }

    @org.springframework.web.bind.annotation.PutMapping("/api/tenants/{id}/policy")
    public TenantService.Policy updatePolicy(@PathVariable UUID id,
                                             @jakarta.validation.Valid @org.springframework.web.bind.annotation.RequestBody TenantService.Policy body) {
        return service.updatePolicy(id, body);
    }
}

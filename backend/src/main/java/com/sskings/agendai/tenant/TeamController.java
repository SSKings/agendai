package com.sskings.agendai.tenant;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** A participação de quem está logado no estabelecimento (3.5g1). */
@RestController
@RequiredArgsConstructor
public class TeamController {

    private final Team team;

    /** Sair do estabelecimento (o único dono não sai: 409). */
    @DeleteMapping("/api/tenants/{id}/membership")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(@PathVariable UUID id) {
        team.leave(id);
    }

    /** Deixar de ser dono e continuar como profissional (o único dono não deixa: 409). */
    @PostMapping("/api/tenants/{id}/membership/step-down")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void stepDown(@PathVariable UUID id) {
        team.stepDown(id);
    }
}

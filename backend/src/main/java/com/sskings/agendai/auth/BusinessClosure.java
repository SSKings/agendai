package com.sskings.agendai.auth;

import com.sskings.agendai.tenant.Team;
import com.sskings.agendai.tenant.TenantService;
import com.sskings.agendai.user.User;
import com.sskings.agendai.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Encerrar o estabelecimento (3.5g2b): confere a senha de quem pede (falha conta para o bloqueio, como trocar a senha)
 * e avisa todos os donos por e-mail — quem tomou a sessão de um deles não encerra o negócio em silêncio, e a carência
 * de 30 dias deixa desistir. Desistir não pede senha (é o caminho de volta) e também avisa.
 */
@Component
@RequiredArgsConstructor
public class BusinessClosure {

    private final AuthService auth;
    private final TenantService tenants;
    private final Team team;
    private final UserRepository users;
    private final AccountNotices notices;

    @Transactional
    public Instant request(User current, UUID tenantId, String password) {
        // a senha antes da trava do estabelecimento: o BCrypt não segura os agendamentos dos outros (transação própria:
        // a falha fica contada mesmo com o 400)
        auth.confirmPassword(current.getId(), password);
        tenants.requireClosable(tenantId);
        Instant when = tenants.scheduleClosure(tenantId);
        String business = tenants.get(tenantId).name();
        users.findAllById(team.owners(tenantId)).forEach(o -> notices.closing(o, business, when));
        return when;
    }

    @Transactional
    public void cancel(UUID tenantId) {
        if (!tenants.cancelClosure(tenantId)) return;
        String business = tenants.get(tenantId).name();
        users.findAllById(team.owners(tenantId)).forEach(o -> notices.closingCancelled(o, business));
    }
}

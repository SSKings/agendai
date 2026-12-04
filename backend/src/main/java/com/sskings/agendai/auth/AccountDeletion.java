package com.sskings.agendai.auth;

import com.sskings.agendai.db.Audit;
import com.sskings.agendai.tenant.Team;
import com.sskings.agendai.user.User;
import com.sskings.agendai.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Excluir a conta (3.5g2c, LGPD): confere a senha (falha conta para o bloqueio), sai de todas as equipes — recusa se
 * for a única dona de um estabelecimento que não está em encerramento — e apaga a conta. Vão junto, em cascata, as
 * sessões, os links por e-mail, os aparelhos conhecidos e os convites que ela criou; os profissionais vinculados ficam
 * sem conta (os agendamentos são do estabelecimento). No log fica só "account.deleted" com o id; o ator vira nulo.
 */
@Component
@RequiredArgsConstructor
public class AccountDeletion {

    private final AuthService auth;
    private final Team team;
    private final UserRepository users;
    private final AccountNotices notices;
    private final Audit audit;

    @Transactional
    public void delete(User current, String password) {
        auth.confirmPassword(current.getId(), password);   // transação própria: a falha fica contada mesmo com o 400
        team.releaseAccount();
        User user = users.findById(current.getId()).orElseThrow();   // a senha acabou de ser conferida nela
        audit.recordFor(user.getId(), "account.deleted", user.getId());
        notices.accountDeleted(user);
        users.delete(user);
    }
}

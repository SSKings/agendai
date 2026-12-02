package com.sskings.agendai.publicbooking;

import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.tenant.PublicAccess;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Descadastro dos lembretes pelo link do e-mail (página pública, sem login; V14). Passa pelo guard da página
 * ({@link PublicAccess}: formato do link, estabelecimento, RLS da transação) e a função só aceita links DESTE
 * estabelecimento, por 90 dias; quem o usa deixa de receber os lembretes dali por aquele canal (os avisos do
 * agendamento seguem). Link desconhecido, vencido ou de outro estabelecimento: 404, sem dizer qual — e nada sobre o
 * endereço sai na resposta. Dono da regra: o banco (V14); este serviço é só a entrada da página.
 */
@Service
@RequiredArgsConstructor
class ReminderPreferences {

    static final String NOT_FOUND = "Link not found";

    @PersistenceContext
    private EntityManager em;

    private final PublicAccess access;

    @Transactional
    public PublicDtos.ReminderPreferenceView set(String slug, String token, boolean optOut) {
        PublicAccess.PublicBusiness business = access.enter(slug);   // o mesmo guard das outras rotas da página
        boolean valid = (Boolean) em.createNativeQuery("SELECT reminder_opt_out(:tenant, :token, :out)")
                .setParameter("tenant", business.id()).setParameter("token", token).setParameter("out", optOut).getSingleResult();
        if (!valid) throw ApiException.notFound(NOT_FOUND);
        return new PublicDtos.ReminderPreferenceView(business.name(), optOut);
    }
}

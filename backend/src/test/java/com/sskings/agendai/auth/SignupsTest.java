package com.sskings.agendai.auth;

import com.sskings.agendai.auth.AuthDtos.RegisterRequest;
import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.notification.AccountMail;
import com.sskings.agendai.security.PasswordStrength;
import com.sskings.agendai.support.MutableClock;
import com.sskings.agendai.tenant.TenantService;
import com.sskings.agendai.user.User;
import com.sskings.agendai.user.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Fronteiras do cadastro que a integração não alcança uma a uma. */
class SignupsTest {

    private final UserRepository users = mock(UserRepository.class);
    private final AccountTokenRepository tokens = mock(AccountTokenRepository.class);
    private final TenantService tenants = mock(TenantService.class);
    private final AccountEmailLimits limits = mock(AccountEmailLimits.class);
    private final AccountMail mail = mock(AccountMail.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final TransactionTemplate tx = mock(TransactionTemplate.class);
    private final MutableClock clock = new MutableClock();
    private final Signups signups = new Signups(users, tokens, tenants, limits, mail, encoder, tx, clock, "https://agendai.app");

    private static RegisterRequest req(String password) {
        return new RegisterRequest("Ana Souza", "ana@x.com", password, "Salão da Ana");
    }

    @Test
    @DisplayName("Senha fraca: 400 antes de qualquer custo ou contagem (a resposta depende só do que foi digitado)")
    void weakPassword() {
        assertThatThrownBy(() -> signups.register(req("password1"), "1.2.3.4")).isInstanceOf(ApiException.class)
                .hasMessage(PasswordStrength.TOO_COMMON);
        verifyNoInteractions(encoder, limits, mail, users);
    }

    @Test
    @DisplayName("Destino acima do limite: o hash é calculado do mesmo jeito (mesmo custo) e nada vai para a fila")
    void limited() {
        when(limits.allow(AccountEmailLimits.Kind.SIGNUP, "1.2.3.4", "ana@x.com")).thenReturn(false);
        signups.register(req("Vagalume4821"), "1.2.3.4");
        verify(encoder).encode("Vagalume4821");
        verifyNoInteractions(mail, users, tx);
    }

    @Test
    @DisplayName("Confirmar: conta já confirmada não muda; sem negócio pendente, só marca o e-mail (nenhum estabelecimento)")
    void complete() {
        User done = new User("Ana", "ana@x.com", "h", Instant.now());
        done.setEmailVerifiedAt(Instant.EPOCH);
        signups.complete(done, true);
        assertThat(done.getEmailVerifiedAt()).isEqualTo(Instant.EPOCH);
        verifyNoInteractions(tenants, tokens);

        User bare = new User("Bia", "bia@x.com", "h", Instant.now());
        signups.complete(bare, true);
        assertThat(bare.getEmailVerifiedAt()).isEqualTo(clock.instant());
        verify(tenants, never()).createFor(any(), anyString());
        verify(tokens).consumeAll(bare.getId(), AccountToken.Purpose.EMAIL_VERIFY, clock.instant());

        User viaReset = new User("Duda", "duda@x.com", "h", Instant.now());
        viaReset.setPendingBusinessName("Nome de Outra Pessoa");
        signups.complete(viaReset, false);
        assertThat(viaReset.getPendingBusinessName()).as("descartado").isNull();
        verify(tenants, never()).createFor(any(), anyString());

        User pending = new User("Caio", "caio@x.com", "h", Instant.now());
        pending.setPendingBusinessName("Estúdio do Caio");
        signups.complete(pending, true);
        verify(tenants).createFor(pending, "Estúdio do Caio");
        assertThat(pending.getPendingBusinessName()).isNull();
        assertThat(pending.isEmailVerified()).isTrue();
    }

    @Test
    @DisplayName("Validade por finalidade: redefinir senha 30 min, confirmar cadastro 24 h")
    void validity() {
        Instant now = clock.instant();
        assertThat(AccountToken.issue(null, AccountToken.Purpose.PASSWORD_RESET, "h", now).getExpiresAt()).isEqualTo(now.plusSeconds(1800));
        assertThat(AccountToken.issue(null, AccountToken.Purpose.EMAIL_VERIFY, "h", now).getExpiresAt()).isEqualTo(now.plusSeconds(86400));
    }

    @Test
    @DisplayName("Cadastro aceito: a requisição só entrega o trabalho à fila; a preparação roda numa transação e, se bater na unicidade (cadastro simultâneo), tenta de novo uma vez")
    @SuppressWarnings("unchecked")
    void registerDefersEverything() {
        when(limits.allow(AccountEmailLimits.Kind.SIGNUP, "1.2.3.4", "ana@x.com")).thenReturn(true);
        when(encoder.encode("Vagalume4821")).thenReturn("hash");
        signups.register(req("Vagalume4821"), "1.2.3.4");
        verifyNoInteractions(users, tokens, tx);
        var job = org.mockito.ArgumentCaptor.forClass(java.util.function.Supplier.class);
        verify(mail).prepareAndSend(job.capture());
        when(tx.execute(any())).thenThrow(new org.springframework.dao.DataIntegrityViolationException("ux_users_email"))
                .thenReturn(java.util.Optional.empty());
        assertThat(job.getValue().get()).isEqualTo(java.util.Optional.empty());
        verify(tx, org.mockito.Mockito.times(2)).execute(any());
    }

    @Test
    @DisplayName("Origem acima do limite: 429 antes do BCrypt")
    void sourceLimitedBeforeHash() {
        when(limits.allow(AccountEmailLimits.Kind.SIGNUP, "1.2.3.4", "ana@x.com")).thenThrow(ApiException.tooManyRequests("Too many requests"));
        assertThatThrownBy(() -> signups.register(req("Vagalume4821"), "1.2.3.4")).hasMessage("Too many requests");
        verifyNoInteractions(encoder, mail);
    }
}

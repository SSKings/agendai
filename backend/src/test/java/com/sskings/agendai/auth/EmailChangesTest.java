package com.sskings.agendai.auth;

import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.common.Tokens;
import com.sskings.agendai.notification.AccountMail;
import com.sskings.agendai.support.MutableClock;
import com.sskings.agendai.user.User;
import com.sskings.agendai.user.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Corridas e fronteiras da troca de e-mail que a integração não alcança uma a uma. */
class EmailChangesTest {

    private final AuthService auth = mock(AuthService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AccountTokenRepository tokens = mock(AccountTokenRepository.class);
    private final AccountEmailLimits limits = mock(AccountEmailLimits.class);
    private final AccountMail mail = mock(AccountMail.class);
    private final MutableClock clock = new MutableClock();
    private final EmailChanges changes = new EmailChanges(auth, users, tokens, limits, mail, mock(com.sskings.agendai.db.Audit.class), mock(TransactionTemplate.class), clock, "https://agendai.app");

    @Test
    @DisplayName("Conta apagada no meio da confirmação, ou o e-mail novo tomado entre a conferência e a gravação: o mesmo 400")
    void races() {
        String raw = Tokens.random();
        UUID id = UUID.randomUUID();
        when(tokens.findUserIdByHash(Tokens.sha256(raw))).thenReturn(Optional.of(id));
        when(users.findByIdForUpdate(id)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> changes.confirm(raw)).isInstanceOf(ApiException.class).hasMessage(PasswordReset.INVALID_LINK);
        verify(tokens, never()).findByHashForUpdate(anyString());

        User ana = new User("Ana", "ana@x.com", "h", clock.instant());
        when(users.findByIdForUpdate(id)).thenReturn(Optional.of(ana));
        when(tokens.findByHashForUpdate(Tokens.sha256(raw))).thenReturn(Optional.of(
                AccountToken.emailChange(id, "nova@x.com", Tokens.sha256(raw), clock.instant())));
        doThrow(new DataIntegrityViolationException("ux_users_email")).when(users).flush();
        assertThatThrownBy(() -> changes.confirm(raw)).isInstanceOf(ApiException.class).hasMessage(PasswordReset.INVALID_LINK);
        verifyNoInteractions(mail);
    }

    @Test
    @DisplayName("Destino acima do limite: nada vai para a fila; conta apagada ao trocar o nome: 401")
    void limitedAndVanished() {
        User ana = new User("Ana", "ana@x.com", "h", clock.instant());
        when(auth.checkCurrentPassword(any(), anyString())).thenReturn(ana);
        when(limits.allow(AccountEmailLimits.Kind.EMAIL_CHANGE, "1.2.3.4", "nova@x.com")).thenReturn(false);
        changes.request(ana, "nova@x.com", "Senha1234", "1.2.3.4");
        verifyNoInteractions(mail);
        when(users.findByIdForUpdate(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> changes.changeName(ana, "Bia")).hasMessage("Authentication required");
        assertThat(EmailChanges.mask("ana.souza@exemplo.com")).isEqualTo("a***@exemplo.com");
    }

    @Test
    @DisplayName("Conta apagada antes de a fila preparar o pedido: nada a mandar")
    void vanishedBeforePrepare() {
        when(users.findByIdForUpdate(any())).thenReturn(Optional.empty());
        assertThat(changes.prepare(UUID.randomUUID(), "ana@x.com", "nova@x.com")).isEmpty();
        verifyNoInteractions(tokens, mail);
    }
}

package com.sskings.agendai.auth;

import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.config.AgendaiProperties;
import com.sskings.agendai.security.JwtService;
import com.sskings.agendai.support.MutableClock;
import com.sskings.agendai.user.User;
import com.sskings.agendai.user.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Corrida que a integração não alcança: o usuário é apagado entre o filtro validar o token e o serviço rodar. */
class AuthServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final RefreshTokens refreshTokens = mock(RefreshTokens.class);
    private final AuthService service;

    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final AccountTokenRepository accountTokens = mock(AccountTokenRepository.class);
    private final Signups signups = mock(Signups.class);

    AuthServiceTest() {
        when(encoder.encode(any())).thenReturn("dummy");
        AgendaiProperties props = new AgendaiProperties(new AgendaiProperties.Jwt("x".repeat(64), 15),
                new AgendaiProperties.Refresh(30, true), new AgendaiProperties.Login(5, 15), new AgendaiProperties.RateLimit(20, 120, 1200, 10),
                65536, new AgendaiProperties.Cors(List.of()));
        service = new AuthService(users, encoder, mock(JwtService.class), refreshTokens, accountTokens, signups, mock(Devices.class), mock(AccountNotices.class), mock(com.sskings.agendai.db.Audit.class), props, new MutableClock());
    }

    @Test
    @DisplayName("Usuário apagado no meio da requisição: logout, troca de senha e refresh respondem 401, sem revogar nada de ninguém")
    void vanishedUser() {
        User gone = new User("Ana", "ana@x.com", "hash", Instant.now());
        when(users.findById(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.logout(gone)).isInstanceOf(ApiException.class).hasMessage("Authentication required");
        when(users.findByIdForUpdate(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.changePassword(gone, new AuthDtos.ChangePasswordRequest("Atual1234", "Nova12345")))
                .isInstanceOf(ApiException.class).hasMessage("Authentication required");
        verifyNoInteractions(refreshTokens);
        when(refreshTokens.rotate("raw")).thenReturn(new RefreshTokens.Issued("novo", UUID.randomUUID()));
        assertThatThrownBy(() -> service.refresh("raw")).isInstanceOf(ApiException.class).hasMessage("Authentication required");
    }

    @Test
    @DisplayName("Conta apagada entre achar o link de confirmação e confirmar: o mesmo 400 do link inválido, nada confirmado")
    void confirmVanishedUser() {
        String raw = com.sskings.agendai.common.Tokens.random();
        when(accountTokens.findUserIdByHash(any())).thenReturn(Optional.of(UUID.randomUUID()));
        when(users.findByIdForUpdate(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.confirmEmail(raw, "Vagalume4821", null)).isInstanceOf(ApiException.class)
                .hasMessage(AuthService.INVALID_LINK);
        org.mockito.Mockito.verify(accountTokens, org.mockito.Mockito.never()).findByHashForUpdate(any());
        verifyNoInteractions(signups);
    }

    @Test
    @DisplayName("Login: um BCrypt em todo caso (inexistente contra o hash de mentira), sempre antes de travar a linha")
    void loginHashesBeforeLocking() {
        assertThatThrownBy(() -> service.login(new AuthDtos.LoginRequest("ghost@x.com", "Senha1234"), null)).hasMessage(AuthService.INVALID_LOGIN);
        org.mockito.Mockito.verify(encoder).matches("Senha1234", "dummy");

        User locked = new User("Ana", "ana@x.com", "h-ana", Instant.now());
        locked.setLockedUntil(Instant.now().plusSeconds(3600));
        when(users.credentialsOf("ana@x.com")).thenReturn(Optional.of(new UserRepository.Credentials(locked.getId(), "h-ana")));
        when(users.findByIdForUpdate(locked.getId())).thenReturn(Optional.of(locked));
        when(encoder.matches("Vagalume4821", "h-ana")).thenReturn(true);
        assertThatThrownBy(() -> service.login(new AuthDtos.LoginRequest("ana@x.com", "Vagalume4821"), null)).hasMessage(AuthService.INVALID_LOGIN);
        var order = org.mockito.Mockito.inOrder(encoder, users);
        order.verify(encoder).matches("Vagalume4821", "h-ana");
        order.verify(users).findByIdForUpdate(locked.getId());
    }

    @Test
    @DisplayName("Senha trocada entre conferir e travar: o que foi conferido não vale (401 e conta como falha)")
    void passwordChangedMeanwhile() {
        User ana = new User("Ana", "ana@x.com", "h-nova", Instant.now());
        ana.setEmailVerifiedAt(Instant.now());
        when(users.credentialsOf("ana@x.com")).thenReturn(Optional.of(new UserRepository.Credentials(ana.getId(), "h-antiga")));
        when(users.findByIdForUpdate(ana.getId())).thenReturn(Optional.of(ana));
        when(encoder.matches("Vagalume4821", "h-antiga")).thenReturn(true);
        assertThatThrownBy(() -> service.login(new AuthDtos.LoginRequest("ana@x.com", "Vagalume4821"), null)).hasMessage(AuthService.INVALID_LOGIN);
        org.assertj.core.api.Assertions.assertThat(ana.getFailedLogins()).isEqualTo(1);

        when(users.findByIdForUpdate(ana.getId())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.login(new AuthDtos.LoginRequest("ana@x.com", "Vagalume4821"), null))
                .as("apagada entre conferir e travar").hasMessage(AuthService.INVALID_LOGIN);
    }
}

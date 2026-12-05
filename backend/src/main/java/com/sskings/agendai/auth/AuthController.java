package com.sskings.agendai.auth;

import com.sskings.agendai.auth.AuthDtos.AuthResponse;
import com.sskings.agendai.auth.AuthDtos.ChangePasswordRequest;
import com.sskings.agendai.auth.AuthDtos.ConfirmEmailRequest;
import com.sskings.agendai.auth.AuthDtos.ForgotPasswordRequest;
import com.sskings.agendai.auth.AuthDtos.ResetPasswordRequest;
import com.sskings.agendai.auth.AuthDtos.LoginRequest;
import com.sskings.agendai.auth.AuthDtos.RegisterRequest;
import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class AuthController {

    /** Cabeçalho exigido no refresh: um formulário de outro site não consegue mandá-lo (defesa extra contra CSRF). */
    static final String CSRF_HEADER = "X-Requested-With";
    static final String CSRF_VALUE = "agendai";

    private final AuthService service;
    private final RefreshCookie cookie;
    private final PasswordReset passwordReset;
    private final Signups signups;
    private final Devices devices;

    /** Sempre 202, com ou sem conta para o e-mail: a conta só vale depois de confirmada pelo link do e-mail. */
    @PostMapping("/api/auth/register")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseEntity<Void> register(@Valid @RequestBody RegisterRequest req, HttpServletRequest http) {
        signups.register(req, http.getRemoteAddr());
        return ResponseEntity.accepted().build();
    }

    /** Confirma o cadastro (link do e-mail + senha do cadastro) e já entra. */
    @PostMapping("/api/auth/email/confirm")
    public ResponseEntity<AuthResponse> confirmEmail(@Valid @RequestBody ConfirmEmailRequest req, HttpServletRequest http,
                                                     @CookieValue(name = Devices.COOKIE, required = false) String device) {
        return respond(HttpStatus.OK, service.confirmEmail(req.token(), req.password(), origin(http, device)));
    }

    private static Devices.Origin origin(HttpServletRequest http, String device) {
        return new Devices.Origin(device, http.getRemoteAddr(), http.getHeader(HttpHeaders.USER_AGENT));
    }

    @PostMapping("/api/auth/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest req, HttpServletRequest http,
                                              @CookieValue(name = Devices.COOKIE, required = false) String device) {
        return respond(HttpStatus.OK, service.login(req, origin(http, device)));
    }

    @PostMapping("/api/auth/refresh")
    public ResponseEntity<AuthResponse> refresh(@CookieValue(name = RefreshCookie.NAME, required = false) String raw,
                                                @RequestHeader(name = CSRF_HEADER, required = false) String marker) {
        if (!CSRF_VALUE.equals(marker)) throw ApiException.forbidden("Missing " + CSRF_HEADER + " header");
        return respond(HttpStatus.OK, service.refresh(raw));
    }

    @PostMapping("/api/auth/logout")
    public ResponseEntity<Void> logout() {
        service.logout(CurrentUser.get(), CurrentUser.sessionId());
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie.cleared()).build();
    }

    /** Sempre 202, com ou sem conta para o e-mail: o link, quando há conta, chega por e-mail. */
    @PostMapping("/api/auth/password/forgot")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseEntity<Void> forgotPassword(@Valid @RequestBody ForgotPasswordRequest req, HttpServletRequest http) {
        passwordReset.forgot(req.email(), http.getRemoteAddr());
        return ResponseEntity.accepted().build();
    }

    /** Senha nova pelo link do e-mail; depois, entrar de novo (todas as sessões foram encerradas). */
    @PostMapping("/api/auth/password/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest req) {
        passwordReset.reset(req.token(), req.newPassword());
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/api/me/password")
    public ResponseEntity<AuthResponse> changePassword(@Valid @RequestBody ChangePasswordRequest req, HttpServletRequest http) {
        return respond(HttpStatus.OK, service.changePassword(CurrentUser.get(), req, http.getHeader(HttpHeaders.USER_AGENT)));
    }

    private ResponseEntity<AuthResponse> respond(HttpStatus status, AuthService.Session s) {
        var r = ResponseEntity.status(status).header(HttpHeaders.SET_COOKIE, cookie.of(s.refreshToken()));
        if (s.device() != null) r.header(HttpHeaders.SET_COOKIE, devices.cookie(s.device()));
        return r.body(s.response());
    }
}

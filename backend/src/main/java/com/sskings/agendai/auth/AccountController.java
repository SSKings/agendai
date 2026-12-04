package com.sskings.agendai.auth;

import com.sskings.agendai.auth.AuthDtos.ChangeEmailRequest;
import com.sskings.agendai.auth.AuthDtos.ChangeNameRequest;
import com.sskings.agendai.auth.AuthDtos.ConfirmEmailChangeRequest;
import com.sskings.agendai.auth.AuthDtos.UserView;
import com.sskings.agendai.security.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Nome e e-mail da conta (3.5e1). */
@RestController
@RequiredArgsConstructor
public class AccountController {

    private final EmailChanges changes;
    private final AccountExport export;
    private final Sessions sessions;
    private final AccountDeletion deletion;
    private final RefreshCookie cookie;

    /** Onde a conta está logada (3.5h1): uma linha por aparelho, a desta requisição marcada. */
    @GetMapping("/api/me/sessions")
    public List<Sessions.SessionView> sessions() {
        return sessions.list(CurrentUser.get().getId(), CurrentUser.sessionId());
    }

    /** Encerra uma sessão (outro aparelho, ou este — aí como sair: o cookie do refresh é apagado). */
    @DeleteMapping("/api/me/sessions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> revokeSession(@PathVariable UUID id) {
        sessions.revoke(CurrentUser.get().getId(), id);
        var ok = ResponseEntity.noContent();
        if (id.equals(CurrentUser.sessionId())) ok.header(HttpHeaders.SET_COOKIE, cookie.cleared());
        return ok.build();
    }

    /** Encerra todas as outras sessões; esta segue. */
    @DeleteMapping("/api/me/sessions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeOtherSessions() {
        sessions.revokeOthers(CurrentUser.get().getId(), CurrentUser.sessionId());
    }

    /** Exclui a conta (com a senha); a sessão acaba junto (o cookie do refresh é apagado). */
    @PostMapping("/api/me/deletion")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> deleteAccount(@Valid @RequestBody AuthDtos.DeleteAccountRequest req) {
        deletion.delete(CurrentUser.get(), req.currentPassword());
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie.cleared()).build();
    }

    /** Os dados da própria conta (LGPD; 3.5g2a). */
    @GetMapping("/api/me/export")
    public AccountExport.AccountExportView export() {
        return export.export(CurrentUser.get());
    }

    @PutMapping("/api/me/name")
    public UserView changeName(@Valid @RequestBody ChangeNameRequest req) {
        return changes.changeName(CurrentUser.get(), req.name());
    }

    /** Sempre 202 (com a senha certa): o link vai ao endereço novo, e só a confirmação troca o e-mail. */
    @PostMapping("/api/me/email")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ResponseEntity<Void> changeEmail(@Valid @RequestBody ChangeEmailRequest req, HttpServletRequest http) {
        changes.request(CurrentUser.get(), req.newEmail(), req.currentPassword(), http.getRemoteAddr());
        return ResponseEntity.accepted().build();
    }

    /** Confirmação pelo link mandado ao endereço novo (não precisa estar logado). */
    @PostMapping("/api/auth/email/change/confirm")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public ResponseEntity<Void> confirmEmailChange(@Valid @RequestBody ConfirmEmailChangeRequest req) {
        changes.confirm(req.token());
        return ResponseEntity.noContent().build();
    }
}

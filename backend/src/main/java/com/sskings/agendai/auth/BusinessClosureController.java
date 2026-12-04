package com.sskings.agendai.auth;

import com.sskings.agendai.auth.AuthDtos.CloseBusinessRequest;
import com.sskings.agendai.auth.AuthDtos.ClosingView;
import com.sskings.agendai.security.CurrentUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Encerrar o estabelecimento e desistir (só o dono; 3.5g2b). Fica em auth porque confere a senha. */
@RestController
@RequiredArgsConstructor
public class BusinessClosureController {

    private final BusinessClosure closure;

    @PostMapping("/api/tenants/{id}/closure")
    public ClosingView requestClosure(@PathVariable UUID id, @Valid @RequestBody CloseBusinessRequest req) {
        return new ClosingView(closure.request(CurrentUser.get(), id, req.currentPassword()));
    }

    @DeleteMapping("/api/tenants/{id}/closure")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelClosure(@PathVariable UUID id) {
        closure.cancel(id);
    }
}

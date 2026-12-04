package com.sskings.agendai.auth;

import com.sskings.agendai.common.NoLinks;
import com.sskings.agendai.common.PlainText;
import com.sskings.agendai.user.User;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.Locale;
import java.util.UUID;

public final class AuthDtos {

    private AuthDtos() {}

    /** 8 a 72 caracteres (o BCrypt ignora o que passa de 72 bytes), com letra e número. */
    static final String PASSWORD_POLICY = "^(?=.*\\p{L})(?=.*\\d).{8,72}$";

    /** Cadastro do dono: a conta e o estabelecimento dele, juntos. */
    public record RegisterRequest(
            @NotBlank @Size(max = 100) @PlainText @NoLinks String name,
            @NotBlank @Email @Size(max = 150) @Pattern(regexp = "^[\\x21-\\x7E]+$", message = "must use only ASCII characters") String email,
            @NotBlank @Pattern(regexp = PASSWORD_POLICY, message = "must have 8 to 72 characters, with letters and numbers") String password,
            // opcional (3.5g3): quem chega por um convite entra na equipe sem criar estabelecimento; em branco = sem
            @io.swagger.v3.oas.annotations.media.Schema(nullable = true) @Size(max = 100) @PlainText @NoLinks String businessName) {
        public RegisterRequest {
            email = normalizeEmail(email);
        }
    }

    public record LoginRequest(@NotBlank @Size(max = 150) String email, @NotBlank @Size(max = 200) String password) {
        public LoginRequest {
            email = normalizeEmail(email);
        }
    }

    public record ChangePasswordRequest(
            @NotBlank @Size(max = 200) String currentPassword,
            @NotBlank @Pattern(regexp = PASSWORD_POLICY, message = "must have 8 to 72 characters, with letters and numbers") String newPassword) {}

    /** "Esqueci a senha": só o e-mail (as mesmas regras do cadastro). */
    public record ForgotPasswordRequest(
            @NotBlank @Email @Size(max = 150) @Pattern(regexp = "^[\\x21-\\x7E]+$", message = "must use only ASCII characters") String email) {
        public ForgotPasswordRequest {
            email = normalizeEmail(email);
        }
    }

    /** Redefinir pelo link do e-mail: o token (do fragmento da URL) e a senha nova, com a política do cadastro. */
    public record ResetPasswordRequest(
            @NotBlank @Size(max = 100) String token,
            @NotBlank @Pattern(regexp = PASSWORD_POLICY, message = "must have 8 to 72 characters, with letters and numbers") String newPassword) {}

    /** Confirmar o cadastro pelo link do e-mail: o token (do fragmento da URL) e a senha escolhida no cadastro. */
    public record ConfirmEmailRequest(@NotBlank @Size(max = 100) String token, @NotBlank @Size(max = 200) String password) {}

    /** Trocar o nome da conta (as mesmas regras do cadastro). */
    public record ChangeNameRequest(@NotBlank @Size(max = 100) @PlainText @NoLinks String name) {}

    /** Encerrar o estabelecimento (3.5g2b): a senha de quem pede, como nas outras ações sem volta fácil. */
    public record CloseBusinessRequest(@NotBlank @Size(max = 200) String currentPassword) {}

    public record ClosingView(java.time.Instant closingAt) {}

    /** Excluir a conta (3.5g2c): a senha atual, como nas outras ações sem volta. */
    public record DeleteAccountRequest(@NotBlank @Size(max = 200) String currentPassword) {}

    /** Pedir a troca do e-mail: o endereço novo (regras do cadastro) e a senha atual. */
    public record ChangeEmailRequest(
            @NotBlank @Email @Size(max = 150) @Pattern(regexp = "^[\\x21-\\x7E]+$", message = "must use only ASCII characters") String newEmail,
            @NotBlank @Size(max = 200) String currentPassword) {
        public ChangeEmailRequest {
            newEmail = normalizeEmail(newEmail);
        }
    }

    /** Confirmar o e-mail novo pelo link mandado a ele. */
    public record ConfirmEmailChangeRequest(@NotBlank @Size(max = 100) String token) {}

    /** "  Ana@X.com " e "ana@x.com" são a mesma conta. */
    static String normalizeEmail(String email) {
        return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
    }

    public record UserView(UUID id, String name, String email) {
        static UserView of(User u) {
            return new UserView(u.getId(), u.getName(), u.getEmail());
        }
    }

    /** O access token vai no corpo (o front guarda só em memória); o refresh vai no cookie HttpOnly. */
    public record AuthResponse(String accessToken, UserView user) {}
}

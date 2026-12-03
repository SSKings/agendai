-- Fase 3.5e1: trocar o e-mail da conta. O pedido manda um link ao endereço novo (que precisa confirmar que é dele);
-- até lá a conta continua com o e-mail antigo. O endereço novo espera no próprio token (new_email), só nos tokens
-- desta finalidade; validade de até 48 h, como a confirmação do cadastro.
ALTER TABLE account_tokens ADD COLUMN new_email VARCHAR(150) CHECK (new_email = lower(new_email));
ALTER TABLE account_tokens DROP CONSTRAINT account_tokens_purpose;
ALTER TABLE account_tokens DROP CONSTRAINT account_tokens_validity;
ALTER TABLE account_tokens ADD CONSTRAINT account_tokens_purpose
    CHECK (purpose IN ('PASSWORD_RESET', 'EMAIL_VERIFY', 'EMAIL_CHANGE'));
ALTER TABLE account_tokens ADD CONSTRAINT account_tokens_validity CHECK (
    expires_at > created_at
    -- sem ELSE: finalidade nova sem validade decidida aqui dá NULL e o CHECK recusa (falha fechada)
    AND expires_at <= created_at + CASE purpose WHEN 'PASSWORD_RESET' THEN interval '1 hour'
                                                WHEN 'EMAIL_VERIFY' THEN interval '48 hours'
                                                WHEN 'EMAIL_CHANGE' THEN interval '48 hours' END);
ALTER TABLE account_tokens ADD CONSTRAINT account_tokens_new_email
    CHECK ((purpose = 'EMAIL_CHANGE') = (new_email IS NOT NULL));

-- Fase 3.5b: confirmação de e-mail no cadastro e fim da enumeração de contas.
--
-- O cadastro passa a responder sempre igual ("enviamos um e-mail"), com ou sem conta para o endereço, e a conta só
-- vale depois de o dono do e-mail abrir o link (e digitar a senha que escolheu). Até lá ela existe sem estabelecimento:
-- o nome do negócio espera em pending_business_name e o estabelecimento nasce na confirmação — conta não confirmada
-- não tem página pública nem manda e-mail a cliente nenhum.

ALTER TABLE users ADD COLUMN email_verified_at TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN pending_business_name VARCHAR(100);
-- contas de antes da 3.5b entraram sem confirmação; contam como confirmadas (já operam, e trocar de e-mail na 3.5e
-- passa a exigir a confirmação do endereço novo)
UPDATE users SET email_verified_at = created_at WHERE email_verified_at IS NULL;
ALTER TABLE users ADD CONSTRAINT users_pending_only_unverified
    CHECK (pending_business_name IS NULL OR email_verified_at IS NULL);

-- Tokens de conta: a finalidade nova (confirmar o e-mail) e a validade por finalidade — redefinir a senha, até 1 h;
-- confirmar o cadastro, até 48 h no banco (a aplicação usa 24 h: o link chega e a pessoa pode abrir no dia seguinte).
DO $$
DECLARE c record;
BEGIN
    FOR c IN SELECT conname FROM pg_constraint
              WHERE conrelid = 'public.account_tokens'::regclass AND contype = 'c'
                AND (pg_get_constraintdef(oid) LIKE '%purpose%' OR pg_get_constraintdef(oid) LIKE '%expires_at%')
    LOOP
        EXECUTE format('ALTER TABLE public.account_tokens DROP CONSTRAINT %I', c.conname);
    END LOOP;
END $$;
ALTER TABLE account_tokens ADD CONSTRAINT account_tokens_purpose CHECK (purpose IN ('PASSWORD_RESET', 'EMAIL_VERIFY'));
ALTER TABLE account_tokens ADD CONSTRAINT account_tokens_validity CHECK (
    expires_at > created_at
    -- sem ELSE: finalidade nova sem validade decidida aqui dá NULL e o CHECK recusa (falha fechada)
    AND expires_at <= created_at + CASE purpose WHEN 'PASSWORD_RESET' THEN interval '1 hour'
                                                WHEN 'EMAIL_VERIFY' THEN interval '48 hours' END);

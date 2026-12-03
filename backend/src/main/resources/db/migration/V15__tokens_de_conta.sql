-- Fase 3.5a: tokens de conta (recuperação de senha; a 3.5b e a 3.5e acrescentam outras finalidades). Como o
-- refresh token: no banco só o SHA-256 do token (256 bits aleatórios, em claro só no e-mail), uso único, validade
-- curta. Sem RLS, como users e refresh_tokens: a conta é global (o pedido acontece antes de existir sessão).
CREATE TABLE account_tokens (
    id          UUID        PRIMARY KEY,
    user_id     UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    purpose     VARCHAR(30) NOT NULL CHECK (purpose IN ('PASSWORD_RESET')),
    token_hash  VARCHAR(64) NOT NULL UNIQUE CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    created_at  TIMESTAMPTZ NOT NULL,
    -- validade de no máximo 1 h, garantida pelo banco (um bug na aplicação não cria link que dura dias)
    expires_at  TIMESTAMPTZ NOT NULL CHECK (expires_at > created_at AND expires_at <= created_at + interval '1 hour'),
    used_at     TIMESTAMPTZ
);
CREATE INDEX ix_account_tokens_user ON account_tokens (user_id);   -- consumir os do usuário; ON DELETE CASCADE
CREATE INDEX ix_account_tokens_expires ON account_tokens (expires_at);   -- limpeza dos vencidos (3.5h)

-- Fase 3.5h1: sessões por aparelho. Cada login é uma sessão (a "família" de refresh tokens do ADR-005, que passa a
-- ter linha própria): a pessoa vê onde está logada e encerra uma sessão sem derrubar as outras. O access token leva o
-- id da sessão ("sid") e só vale com ela ativa (o filtro confere a cada requisição, como já confere a conta).
-- device: navegador e sistema por uma lista fechada (nunca o User-Agent cru). Sem IP. Sem RLS, como refresh_tokens.
CREATE TABLE user_sessions (
    id            UUID        PRIMARY KEY,
    user_id       UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    device        VARCHAR(80) NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL,
    last_used_at  TIMESTAMPTZ NOT NULL,
    revoked_at    TIMESTAMPTZ
);
CREATE INDEX ix_user_sessions_user ON user_sessions (user_id);   -- a lista e o ON DELETE CASCADE de users

-- as famílias que já existem viram sessões (ativas só as que ainda têm um token utilizável)
INSERT INTO user_sessions (id, user_id, device, created_at, last_used_at, revoked_at)
SELECT family_id, (array_agg(user_id))[1], 'aparelho anterior à lista de sessões', min(created_at), max(created_at),
       CASE WHEN bool_and(revoked_at IS NOT NULL OR used_at IS NOT NULL OR expires_at <= now()) THEN now() END
  FROM refresh_tokens GROUP BY family_id;

ALTER TABLE refresh_tokens ADD CONSTRAINT fk_refresh_tokens_session
    FOREIGN KEY (family_id) REFERENCES user_sessions (id) ON DELETE CASCADE;

-- Limpeza da conta (3.5h1, papel worker, AccountsCleanup): apaga o que já não serve a ninguém, em lotes. Os prazos
-- ficam no banco (quem chama não adianta o relógio: LEAST com now()):
--  - refresh tokens vencidos há 7 dias (o reuso de um token já vencido deixa de derrubar a sessão: só dá 401);
--  - sessões encerradas há 7 dias, e as sem token nenhum (todos vencidos e apagados) com mais de 7 dias;
--  - links de conta (redefinição, confirmação, troca de e-mail) vencidos há 1 dia;
--  - contas nunca confirmadas, com mais de 7 dias e sem link de confirmação valendo (não chegaram a existir: nada
--    delas foi publicado nem mandou e-mail a cliente, 3.5b);
--  - o bloqueio progressivo de quem não se bloqueia há 30 dias volta do zero.
-- Os convites (tabela do catálogo, com RLS) têm limpeza própria: invites_purge, abaixo.
CREATE INDEX ix_refresh_tokens_expires ON refresh_tokens (expires_at);
CREATE INDEX ix_user_sessions_created ON user_sessions (created_at) WHERE revoked_at IS NULL;
CREATE INDEX ix_user_sessions_revoked ON user_sessions (revoked_at) WHERE revoked_at IS NOT NULL;
CREATE INDEX ix_users_unconfirmed ON users (created_at) WHERE email_verified_at IS NULL;
CREATE INDEX ix_users_locked ON users (locked_until) WHERE locked_until IS NOT NULL;

CREATE FUNCTION accounts_cleanup(at_ts timestamptz, max_rows integer) RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
DECLARE
    t timestamptz := LEAST(at_ts, now());
    lim integer := GREATEST(1, LEAST(COALESCE(max_rows, 1), 10000));
    n integer;
    total integer := 0;
BEGIN
    DELETE FROM refresh_tokens WHERE id IN (
        SELECT id FROM refresh_tokens WHERE expires_at < t - interval '7 days' LIMIT lim);
    GET DIAGNOSTICS n = ROW_COUNT; total := GREATEST(total, n);

    DELETE FROM user_sessions WHERE id IN (
        SELECT id FROM user_sessions WHERE revoked_at < t - interval '7 days' LIMIT lim);
    GET DIAGNOSTICS n = ROW_COUNT; total := GREATEST(total, n);

    -- ativas sem token nenhum (todos vencidos e apagados acima): já não renovam
    DELETE FROM user_sessions WHERE id IN (
        SELECT s.id FROM user_sessions s
         WHERE s.revoked_at IS NULL AND s.created_at < t - interval '7 days'
           AND NOT EXISTS (SELECT 1 FROM refresh_tokens r WHERE r.family_id = s.id)
         LIMIT lim);
    GET DIAGNOSTICS n = ROW_COUNT; total := GREATEST(total, n);

    DELETE FROM account_tokens WHERE id IN (
        SELECT id FROM account_tokens WHERE expires_at < t - interval '1 day' LIMIT lim);
    GET DIAGNOSTICS n = ROW_COUNT; total := GREATEST(total, n);

    DELETE FROM users WHERE id IN (
        SELECT u.id FROM users u
         WHERE u.email_verified_at IS NULL AND u.created_at < t - interval '7 days'
           AND NOT EXISTS (SELECT 1 FROM account_tokens a WHERE a.user_id = u.id AND a.expires_at > t)
         LIMIT lim
           FOR UPDATE SKIP LOCKED);   -- quem está confirmando agora (linha presa) fica para a próxima passada
    GET DIAGNOSTICS n = ROW_COUNT; total := GREATEST(total, n);

    UPDATE users SET failed_logins = 0, lock_count = 0, locked_until = NULL WHERE id IN (
        SELECT id FROM users WHERE locked_until < t - interval '30 days' LIMIT lim FOR UPDATE SKIP LOCKED);
    GET DIAGNOSTICS n = ROW_COUNT; total := GREATEST(total, n);
    RETURN total;   -- o maior lote de um tipo: igual a max_rows, há mais a fazer
END
$$;
REVOKE EXECUTE ON FUNCTION accounts_cleanup(timestamptz, integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION accounts_cleanup(timestamptz, integer) TO agendai_role_worker;

-- Convites usados, revogados ou vencidos há 30 dias (3.5h1, papel worker, InvitesCleanup no catálogo).
CREATE INDEX ix_invites_ended ON invites ((LEAST(used_at, revoked_at, expires_at)));
CREATE FUNCTION invites_purge(at_ts timestamptz, max_rows integer) RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
DECLARE
    n integer;
BEGIN
    DELETE FROM invites WHERE id IN (
        SELECT id FROM invites WHERE LEAST(used_at, revoked_at, expires_at) < LEAST(at_ts, now()) - interval '30 days'
         LIMIT GREATEST(1, LEAST(COALESCE(max_rows, 1), 10000)));
    GET DIAGNOSTICS n = ROW_COUNT;
    RETURN n;
END
$$;
REVOKE EXECUTE ON FUNCTION invites_purge(timestamptz, integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION invites_purge(timestamptz, integer) TO agendai_role_worker;

-- Fase 3.5f: RLS por papel e log de auditoria das ações sensíveis.
--
-- 1) Papel no banco. Até aqui o RLS dizia "deste estabelecimento" e a aplicação dizia "só o dono". Agora o banco
--    também diz: só o dono altera participações (a equipe), o próprio estabelecimento e os links antigos. Um bug que
--    pulasse o guard do dono (TenantAccess.owner) num desses caminhos esbarra no banco. A checagem na aplicação fica
--    (é ela que dá a resposta certa, 403).
--    app_role() lê a participação de quem está logado no estabelecimento da transação; SECURITY DEFINER porque é
--    usada dentro das políticas de memberships (sem isso, a política consultaria a própria tabela: recursão).
CREATE FUNCTION app_role() RETURNS varchar
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS
$$ SELECT role FROM memberships WHERE tenant_id = app_tenant() AND user_id = app_user() $$;
REVOKE EXECUTE ON FUNCTION app_role() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION app_role() TO agendai_role_api;

DROP POLICY memberships_change ON memberships;
CREATE POLICY memberships_change ON memberships FOR UPDATE
    USING (tenant_id = app_tenant() AND app_role() = 'OWNER') WITH CHECK (tenant_id = app_tenant());
DROP POLICY memberships_delete ON memberships;
CREATE POLICY memberships_delete ON memberships FOR DELETE
    USING (tenant_id = app_tenant() AND app_role() = 'OWNER');

DROP POLICY tenants_change ON tenants;
CREATE POLICY tenants_change ON tenants FOR UPDATE
    USING (id = app_tenant() AND app_role() = 'OWNER') WITH CHECK (id = app_tenant());

DROP POLICY tenant_slug_aliases_own ON tenant_slug_aliases;
CREATE POLICY tenant_slug_aliases_read ON tenant_slug_aliases FOR SELECT USING (tenant_id = app_tenant());
CREATE POLICY tenant_slug_aliases_write ON tenant_slug_aliases FOR INSERT
    WITH CHECK (tenant_id = app_tenant() AND app_role() = 'OWNER');
CREATE POLICY tenant_slug_aliases_remove ON tenant_slug_aliases FOR DELETE
    USING (tenant_id = app_tenant() AND app_role() = 'OWNER');

-- 2) Log de auditoria: quem fez o quê, em quê, quando e de que rede — só ids e códigos de ação, nenhum dado pessoal
--    (nem e-mail, nem nome, nem conteúdo). Só cresce pela função audit_write (a API não lê, não altera e não apaga
--    a tabela: um invasor com a API não apaga o rastro); o dono lê os do estabelecimento por audit_recent; o worker
--    apaga os de mais de 180 dias por audit_purge (o banco garante o piso).
CREATE TABLE audit_log (
    id          UUID        PRIMARY KEY,
    tenant_id   UUID        REFERENCES tenants (id) ON DELETE CASCADE,
    actor_id    UUID        REFERENCES users (id) ON DELETE SET NULL,
    action      VARCHAR(40) NOT NULL CHECK (action ~ '^[a-z]+(\.[a-z_]+)+$'),
    target_id   UUID,
    network     VARCHAR(45) CHECK (network ~ '^[0-9a-f.:/x]+$'),
    created_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_audit_log_tenant ON audit_log (tenant_id, created_at DESC);
CREATE INDEX ix_audit_log_created ON audit_log (created_at);
CREATE INDEX ix_audit_log_actor ON audit_log (actor_id);   -- o ON DELETE SET NULL não varre a tabela

DO $$
DECLARE r record;
BEGIN
    FOR r IN SELECT DISTINCT a.grantee FROM pg_class c, aclexplode(c.relacl) a
              WHERE c.oid = 'public.audit_log'::regclass AND a.grantee <> c.relowner
    LOOP
        EXECUTE format('REVOKE ALL ON public.audit_log FROM %s', CASE WHEN r.grantee = 0 THEN 'PUBLIC' ELSE r.grantee::regrole::text END);
    END LOOP;
END $$;

-- Grava uma linha. O ator é o usuário da transação (app_user) ou, nas ações feitas pelo link do e-mail (redefinir a
-- senha, confirmar o e-mail) e no bloqueio, a conta afetada, passada pela aplicação — mesmo que o navegador que abriu
-- o link esteja logado em outra conta. O estabelecimento vem do parâmetro só se for o da transação (ou nenhum, nas
-- ações da conta).
CREATE FUNCTION audit_write(act varchar, tenant uuid, target uuid, net varchar, actor uuid DEFAULT NULL) RETURNS void
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
BEGIN
    IF tenant IS NOT NULL AND tenant IS DISTINCT FROM app_tenant() THEN
        RAISE EXCEPTION 'auditoria fora do estabelecimento da transação';
    END IF;
    INSERT INTO audit_log (id, tenant_id, actor_id, action, target_id, network, created_at)
    VALUES (gen_random_uuid(), tenant, coalesce(actor, app_user()), act, target, net, now());
END
$$;
REVOKE EXECUTE ON FUNCTION audit_write(varchar, uuid, uuid, varchar, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION audit_write(varchar, uuid, uuid, varchar, uuid) TO agendai_role_api;

-- O dono lê as mais recentes do estabelecimento da transação (até 200).
CREATE FUNCTION audit_recent(max_rows integer)
    RETURNS TABLE (action varchar, actor_id uuid, target_id uuid, network varchar, created_at timestamptz)
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS
$$ SELECT a.action, a.actor_id, a.target_id, a.network, a.created_at FROM audit_log a
    WHERE app_role() = 'OWNER' AND a.tenant_id = app_tenant()
    ORDER BY a.created_at DESC LIMIT GREATEST(1, LEAST(COALESCE(max_rows, 1), 200)) $$;
REVOKE EXECUTE ON FUNCTION audit_recent(integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION audit_recent(integer) TO agendai_role_api;

-- Retenção: o worker apaga o que passou de 180 dias, em lotes; o banco garante o piso (nada mais novo que 180 dias,
-- seja qual for a data pedida).
CREATE FUNCTION audit_purge(before timestamptz, max_rows integer) RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
DECLARE n integer;
BEGIN
    DELETE FROM audit_log WHERE id IN (
        SELECT id FROM audit_log WHERE created_at < LEAST(before, now() - interval '180 days')
         LIMIT GREATEST(1, LEAST(COALESCE(max_rows, 1), 10000)));
    GET DIAGNOSTICS n = ROW_COUNT;
    RETURN n;
END
$$;
REVOKE EXECUTE ON FUNCTION audit_purge(timestamptz, integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION audit_purge(timestamptz, integer) TO agendai_role_worker;

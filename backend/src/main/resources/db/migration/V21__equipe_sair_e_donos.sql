-- Fase 3.5g1: sair da equipe, segundo dono e transferência da propriedade.
--
-- 1) Sair: quem participa apaga a PRÓPRIA participação (o dono só apaga as dos outros pela política da V20). A FK de
--    professionals.user_id (ON DELETE SET NULL, V5) desfaz o vínculo com o profissional; os agendamentos ficam.
CREATE POLICY memberships_leave ON memberships FOR DELETE
    USING (tenant_id = app_tenant() AND user_id = app_user());

--    E um dono não apaga nem rebaixa outro dono (ADR-017): as políticas da V20 passam a valer, para o dono, só sobre
--    as participações de profissionais e a própria — um caminho que pule a classe Team não derruba o sócio.
DROP POLICY memberships_change ON memberships;
CREATE POLICY memberships_change ON memberships FOR UPDATE
    USING (tenant_id = app_tenant() AND app_role() = 'OWNER' AND (role <> 'OWNER' OR user_id = app_user()))
    WITH CHECK (tenant_id = app_tenant());
DROP POLICY memberships_delete ON memberships;
CREATE POLICY memberships_delete ON memberships FOR DELETE
    USING (tenant_id = app_tenant() AND app_role() = 'OWNER' AND (role <> 'OWNER' OR user_id = app_user()));

-- 2) Todo estabelecimento tem pelo menos um dono. A aplicação confere antes (e responde 409), com a trava de escrita
--    do estabelecimento; o banco garante, inclusive contra um caminho que esqueça a checagem. Vale para sair, deixar
--    de ser dono e apagar a conta (users → memberships em cascata); não vale quando o próprio estabelecimento some.
--    SECURITY DEFINER: precisa ver os donos mesmo com o RLS. Função de gatilho: não é chamada por ninguém.
--    Duas transações simultâneas (cada dono saindo) se veriam como "ainda há outro dono": a função pega a mesma trava
--    de escrita do estabelecimento que a aplicação (TenantAccess.lock, reentrante na mesma sessão) e só então conta —
--    quem chega depois espera o outro terminar e já vê a saída dele (premissa: READ COMMITTED, o padrão da aplicação —
--    cada comando da função enxerga o que foi confirmado até ali).
CREATE FUNCTION memberships_keep_owner() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended(OLD.tenant_id::text, 0));
    IF EXISTS (SELECT 1 FROM tenants WHERE id = OLD.tenant_id)
       AND NOT EXISTS (SELECT 1 FROM memberships WHERE tenant_id = OLD.tenant_id AND role = 'OWNER') THEN
        RAISE EXCEPTION 'o estabelecimento ficaria sem dono' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END
$$;
REVOKE EXECUTE ON FUNCTION memberships_keep_owner() FROM PUBLIC;

CREATE TRIGGER memberships_keep_owner AFTER DELETE OR UPDATE OF role ON memberships
    FOR EACH ROW WHEN (OLD.role = 'OWNER') EXECUTE FUNCTION memberships_keep_owner();

-- Fase 3.5g2c: excluir a conta.
--
-- Apagar a conta apaga as participações em cascata (users → memberships, V1) e o gatilho da V21 garante que nenhum
-- estabelecimento fique sem dono. Exceção nova: o estabelecimento EM ENCERRAMENTO (closing_at, V23) — o dono que já
-- pediu para apagar o negócio pode apagar a conta sem esperar a carência; o estabelecimento segue sem dono, fora do
-- ar (os profissionais seguem na equipe, sem dono), até a purga (ADR-017/ADR-018). Só para DELETE: o UPDATE do papel
-- (deixar de ser dono) continua barrado. A aplicação confere o mesmo antes (409) e pega as travas em ordem fixa.
CREATE OR REPLACE FUNCTION memberships_keep_owner() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
BEGIN
    PERFORM pg_advisory_xact_lock(hashtextextended(OLD.tenant_id::text, 0));
    -- a exceção vale só para apagar a participação (a conta saindo); rebaixar o único dono continua barrado
    IF EXISTS (SELECT 1 FROM tenants WHERE id = OLD.tenant_id AND (closing_at IS NULL OR TG_OP = 'UPDATE'))
       AND NOT EXISTS (SELECT 1 FROM memberships WHERE tenant_id = OLD.tenant_id AND role = 'OWNER') THEN
        RAISE EXCEPTION 'o estabelecimento ficaria sem dono' USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END
$$;
REVOKE EXECUTE ON FUNCTION memberships_keep_owner() FROM PUBLIC;

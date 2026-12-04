-- Fase 3.5g2b: encerrar o estabelecimento, com carência.
--
-- 1) O dono pede o encerramento: closing_at = quando ele será apagado (30 dias depois, a carência — dá para desistir
--    até lá e exportar os dados). Desde o pedido, a página pública sai do ar (tenant_by_slug não o acha mais) e o
--    painel não aceita agendamento novo; a equipe continua entrando, para exportar e conferir.
ALTER TABLE tenants ADD COLUMN closing_at TIMESTAMPTZ;
CREATE INDEX ix_tenants_closing ON tenants (closing_at) WHERE closing_at IS NOT NULL;

-- 2) Os links de um estabelecimento apagado não voltam ao mercado (ADR-015): outro estabelecimento com o endereço que
--    os clientes deste conhecem seria uma página falsa com o nome trocado. Só o link, sem nada que identifique o
--    estabelecimento; só o dono das tabelas toca (as funções abaixo).
CREATE TABLE retired_slugs (
    slug        VARCHAR(60) PRIMARY KEY,
    retired_at  TIMESTAMPTZ NOT NULL
);
DO $$
DECLARE r record;
BEGIN
    FOR r IN SELECT DISTINCT a.grantee FROM pg_class c, aclexplode(c.relacl) a
              WHERE c.oid = 'public.retired_slugs'::regclass AND a.grantee <> c.relowner
    LOOP
        EXECUTE format('REVOKE ALL ON public.retired_slugs FROM %s', CASE WHEN r.grantee = 0 THEN 'PUBLIC' ELSE r.grantee::regrole::text END);
    END LOOP;
END $$;

-- Mesmas assinaturas: o EXECUTE de cada papel fica como está.
CREATE OR REPLACE FUNCTION slug_taken(candidate text) RETURNS boolean
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS
$$ SELECT EXISTS (SELECT 1 FROM tenants WHERE slug = candidate)
       OR EXISTS (SELECT 1 FROM tenant_slug_aliases WHERE slug = candidate)
       OR EXISTS (SELECT 1 FROM retired_slugs WHERE slug = candidate) $$;

CREATE OR REPLACE FUNCTION tenant_by_slug(candidate text) RETURNS uuid
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS
$$ SELECT t.id FROM tenants t
    WHERE t.closing_at IS NULL
      AND t.id = coalesce((SELECT id FROM tenants WHERE slug = candidate),
                          (SELECT tenant_id FROM tenant_slug_aliases WHERE slug = candidate)) $$;

-- 3) O worker apaga os que passaram da carência, em lotes: aposenta os links, apaga o estabelecimento (tudo dele vai
--    em cascata: equipe, catálogo, agenda, clientes, agendamentos, eventos pendentes e o log de auditoria dele — o
--    titular pediu para apagar) e deixa uma linha de auditoria sem estabelecimento ("tenant.purged", alvo = o id,
--    ator = quem pediu o encerramento). A
--    trava de escrita do estabelecimento (a mesma do TenantAccess.lock) espera quem estiver gravando nele.
CREATE FUNCTION tenants_purge_closed(at_ts timestamptz, max_rows integer) RETURNS integer
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS
$$
DECLARE
    t record;
    n integer := 0;
    who uuid;
BEGIN
    FOR t IN SELECT id, slug FROM tenants
              WHERE closing_at <= LEAST(at_ts, now())   -- quem chama não adianta o relógio
              ORDER BY closing_at, id
              LIMIT GREATEST(1, LEAST(COALESCE(max_rows, 1), 100))
    LOOP
        PERFORM pg_advisory_xact_lock(hashtextextended(t.id::text, 0));
        -- desistiu enquanto esperava a trava: fica
        CONTINUE WHEN NOT EXISTS (SELECT 1 FROM tenants WHERE id = t.id AND closing_at <= LEAST(at_ts, now()));
        INSERT INTO retired_slugs (slug, retired_at)
        SELECT s, now() FROM (SELECT t.slug AS s UNION SELECT slug FROM tenant_slug_aliases WHERE tenant_id = t.id) x
        ON CONFLICT (slug) DO NOTHING;
        -- os agendamentos antes: eles apontam (sem cascata) para serviço, profissional e cliente, que a cascata do
        -- estabelecimento apagaria primeiro
        -- quem pediu o encerramento (o log do estabelecimento vai junto com ele): fica na linha que sobra
        SELECT actor_id INTO who FROM audit_log WHERE tenant_id = t.id AND action = 'tenant.closure_requested'
         ORDER BY created_at DESC LIMIT 1;
        DELETE FROM bookings WHERE tenant_id = t.id;
        DELETE FROM tenants WHERE id = t.id;
        INSERT INTO audit_log (id, tenant_id, actor_id, action, target_id, network, created_at)
        VALUES (gen_random_uuid(), NULL, who, 'tenant.purged', t.id, NULL, now());
        n := n + 1;
    END LOOP;
    RETURN n;
END
$$;
REVOKE EXECUTE ON FUNCTION tenants_purge_closed(timestamptz, integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION tenants_purge_closed(timestamptz, integer) TO agendai_role_worker;

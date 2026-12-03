-- Fase 3.5e2: editar o estabelecimento (nome, link, fuso, contato).
--
-- Contato que aparece na página pública: telefone (só dígitos) e endereço, opcionais.
ALTER TABLE tenants ADD COLUMN contact_phone VARCHAR(13) CHECK (contact_phone ~ '^[0-9]{10,13}$');
ALTER TABLE tenants ADD COLUMN address VARCHAR(200);

-- Links antigos: quem troca o link (slug) do estabelecimento continua atendendo pelo antigo — os e-mails já mandados
-- levam o link (página do cliente, link pessoal, descadastro dos lembretes) — e ninguém mais pode tomá-lo (seria a
-- página de outro com o endereço que os clientes deste conhecem). Até 3 por estabelecimento.
CREATE TABLE tenant_slug_aliases (
    slug        VARCHAR(60) PRIMARY KEY CHECK (slug ~ '^[a-z0-9]+(-[a-z0-9]+)*$'),
    tenant_id   UUID        NOT NULL REFERENCES tenants (id) ON DELETE CASCADE,
    created_at  TIMESTAMPTZ NOT NULL
);
CREATE INDEX ix_tenant_slug_aliases_tenant ON tenant_slug_aliases (tenant_id);
ALTER TABLE tenant_slug_aliases ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_slug_aliases_own ON tenant_slug_aliases
    USING (tenant_id = app_tenant()) WITH CHECK (tenant_id = app_tenant());

-- As funções de sempre passam a enxergar os links antigos (mesma assinatura: o EXECUTE de cada papel fica como está).
CREATE OR REPLACE FUNCTION slug_taken(candidate text) RETURNS boolean
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS
$$ SELECT EXISTS (SELECT 1 FROM tenants WHERE slug = candidate)
       OR EXISTS (SELECT 1 FROM tenant_slug_aliases WHERE slug = candidate) $$;

CREATE OR REPLACE FUNCTION tenant_by_slug(candidate text) RETURNS uuid
    LANGUAGE sql STABLE SECURITY DEFINER SET search_path = public, pg_temp AS
$$ SELECT coalesce((SELECT id FROM tenants WHERE slug = candidate),
                   (SELECT tenant_id FROM tenant_slug_aliases WHERE slug = candidate)) $$;

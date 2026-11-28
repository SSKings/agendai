-- Fase 3c1: cada papel executa só as funções que usa. Os papéis de grupo agendai_role_api e agendai_role_worker vêm do
-- db-init (deploy/db-init/01-roles.sh; nos testes, db/test-roles.sql). Antes, toda função tinha EXECUTE para PUBLIC:
-- a API, exposta à internet, podia chamar a limpeza dos eventos ou a retenção; o worker, as funções da página pública.

-- RLS e cadastro (as políticas chamam app_user/app_tenant com os direitos de quem consulta): só a API
REVOKE EXECUTE ON FUNCTION app_user(), app_tenant(), tenant_unclaimed(uuid), slug_taken(text),
    redeem_invite(text, timestamptz), tenant_by_slug(text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION app_user(), app_tenant(), tenant_unclaimed(uuid), slug_taken(text),
    redeem_invite(text, timestamptz), tenant_by_slug(text) TO agendai_role_api;

-- jobs e eventos: só o worker
REVOKE EXECUTE ON FUNCTION expire_pending_bookings(timestamptz), anonymize_stale_customers(timestamptz, integer),
    outbox_claim(integer), outbox_published(uuid[], timestamptz), outbox_backlog(),
    outbox_purge(timestamptz, integer), processed_events_purge(timestamptz, integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION expire_pending_bookings(timestamptz), anonymize_stale_customers(timestamptz, integer),
    outbox_claim(integer), outbox_published(uuid[], timestamptz), outbox_backlog(),
    outbox_purge(timestamptz, integer), processed_events_purge(timestamptz, integer) TO agendai_role_worker;

-- idempotência do worker: só ele, e só INSERT (o "ON CONFLICT DO NOTHING" do EmailWorker não precisa de SELECT; a
-- limpeza é pela função). A API recebia DML em toda tabela nova pelos privilégios padrão.
DO $$
DECLARE r record;
BEGIN
    FOR r IN SELECT DISTINCT a.grantee FROM pg_class c, aclexplode(c.relacl) a
              WHERE c.oid = 'public.processed_events'::regclass AND a.grantee <> c.relowner
    LOOP
        EXECUTE format('REVOKE ALL ON public.processed_events FROM %s',
                       CASE WHEN r.grantee = 0 THEN 'PUBLIC' ELSE r.grantee::regrole::text END);
    END LOOP;
END $$;
GRANT INSERT ON processed_events TO agendai_role_worker;

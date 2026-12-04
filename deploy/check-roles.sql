-- Conferência dos papéis do banco depois de um deploy (o CI roda no banco que passou pelo upgrade). Em produção, com o
-- superusuário: psql -c "SET agendai.check_app = '<DATABASE_USERNAME>'; SET agendai.check_worker = '<DATABASE_WORKER_USERNAME>';"
--               -f deploy/check-roles.sql
-- Qualquer linha de erro aborta (ON_ERROR_STOP): o deploy não é dado como pronto.
\set ON_ERROR_STOP on
DO $$
DECLARE
    app    text := current_setting('agendai.check_app');
    worker text := current_setting('agendai.check_worker');
    bad    text;
BEGIN
    IF pg_has_role(app, 'agendai_role_worker', 'MEMBER') THEN
        RAISE EXCEPTION 'o login da API (%) está no grupo do worker', app;
    END IF;
    IF pg_has_role(worker, 'agendai_role_api', 'MEMBER') THEN
        RAISE EXCEPTION 'o login do worker (%) está no grupo da API', worker;
    END IF;
    SELECT string_agg(p.proname, ', ') INTO bad FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
     WHERE n.nspname = 'public'
       AND NOT EXISTS (SELECT 1 FROM pg_depend d WHERE d.objid = p.oid AND d.deptype = 'e')   -- as de extensão (btree_gist)
       AND (p.proacl IS NULL OR EXISTS (SELECT 1 FROM aclexplode(p.proacl) a WHERE a.grantee = 0));
    IF bad IS NOT NULL THEN RAISE EXCEPTION 'funções executáveis por todos: %', bad; END IF;
    -- pelo oid, não pelo nome: a ordem das condições do WHERE não é garantida
    SELECT string_agg(c.relname, ', ') INTO bad FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
     WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p') AND c.relname <> 'processed_events'
       AND has_table_privilege(worker, c.oid, 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE');
    IF bad IS NOT NULL THEN RAISE EXCEPTION 'o worker mexe em tabelas de estabelecimento: %', bad; END IF;
    IF has_table_privilege(app, 'public.processed_events', 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE') THEN
        RAISE EXCEPTION 'a API mexe na idempotência do worker';
    END IF;
    -- 3.5f: o log de auditoria só cresce pela função; a API não lê nem apaga o rastro, e só o worker o expira
    IF to_regclass('public.audit_log') IS NOT NULL
       AND (has_table_privilege(app, 'public.audit_log', 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE')
            OR has_function_privilege(app, 'audit_purge(timestamptz, integer)', 'EXECUTE')
            OR has_function_privilege(worker, 'audit_write(varchar, uuid, uuid, varchar, uuid)', 'EXECUTE')) THEN
        RAISE EXCEPTION 'log de auditoria aberto a quem não devia';
    END IF;
    IF to_regclass('public.reminder_opt_outs') IS NOT NULL
       AND (has_table_privilege(app, 'public.reminder_opt_outs', 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE')
            OR has_table_privilege(app, 'public.reminder_links', 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE')) THEN
        RAISE EXCEPTION 'a API mexe direto no descadastro dos lembretes (só pela função)';
    END IF;
    IF to_regclass('public.reminders_sent') IS NOT NULL
       AND has_table_privilege(app, 'public.reminders_sent', 'SELECT,INSERT,UPDATE,DELETE,TRUNCATE') THEN
        RAISE EXCEPTION 'a API mexe no registro dos lembretes';
    END IF;
    IF has_function_privilege(app, 'outbox_purge(timestamptz, integer)', 'EXECUTE')
       OR (to_regprocedure('reminders_claim(integer)') IS NOT NULL
           AND (has_function_privilege(app, 'reminders_claim(integer)', 'EXECUTE')
                OR has_function_privilege(app, 'outbox_enqueue(uuid, varchar, jsonb, timestamptz)', 'EXECUTE')
                OR has_function_privilege(app, 'reminders_purge(timestamptz, integer)', 'EXECUTE')))
       OR has_function_privilege(worker, 'tenant_by_slug(text)', 'EXECUTE')
       OR (to_regprocedure('reminder_link(uuid, varchar)') IS NOT NULL
           AND (has_function_privilege(app, 'reminder_link(uuid, varchar)', 'EXECUTE')
                OR has_function_privilege(worker, 'reminder_opt_out(uuid, text, boolean)', 'EXECUTE')))
       -- limpezas que apagam contas e estabelecimentos: só o worker (3.5g2b, 3.5h1)
       OR (to_regprocedure('tenants_purge_closed(timestamptz, integer)') IS NOT NULL
           AND has_function_privilege(app, 'tenants_purge_closed(timestamptz, integer)', 'EXECUTE'))
       OR (to_regprocedure('accounts_cleanup(timestamptz, integer)') IS NOT NULL
           AND (has_function_privilege(app, 'accounts_cleanup(timestamptz, integer)', 'EXECUTE')
                OR has_function_privilege(app, 'invites_purge(timestamptz, integer)', 'EXECUTE'))) THEN
        RAISE EXCEPTION 'função do papel errado executável';
    END IF;
    -- ADR-019: o usuário das cópias só lê (opcional: SET agendai.check_backup = '<DATABASE_BACKUP_USERNAME>')
    IF coalesce(current_setting('agendai.check_backup', true), '') <> '' THEN
        IF EXISTS (SELECT 1 FROM pg_roles r WHERE r.rolname = current_setting('agendai.check_backup')
                    AND (r.rolsuper OR r.rolcreaterole OR r.rolcreatedb OR r.rolreplication
                         OR pg_has_role(r.rolname, 'agendai_role_api', 'MEMBER')
                         OR pg_has_role(r.rolname, 'agendai_role_worker', 'MEMBER')
                         OR pg_has_role(r.rolname, 'pg_write_all_data', 'MEMBER'))) THEN
            RAISE EXCEPTION 'o usuário das cópias de segurança tem privilégio a mais';
        END IF;
        SELECT string_agg(c.relname, ', ') INTO bad FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
         WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p')
           AND has_table_privilege(current_setting('agendai.check_backup'), c.oid, 'INSERT,UPDATE,DELETE,TRUNCATE');
        IF bad IS NOT NULL THEN RAISE EXCEPTION 'o usuário das cópias escreve em: %', bad; END IF;
    END IF;
    RAISE NOTICE 'papéis do banco conferidos: API=%, worker=%', app, worker;
END $$;

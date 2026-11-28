-- Testes com os mesmos papéis da produção (deploy/db-init/01-roles.sh): o superusuário só cria; o dono migra; a
-- aplicação só tem DML e NÃO ignora o RLS. Sem isso, um teste de RLS rodando como superusuário provaria nada.
-- Os testes sobem um processo que faz tudo (como em dev): agendai_app fica nos dois grupos. As sondas, cada uma num grupo
-- só, provam o que a API e o worker de produção podem e não podem (WorkerDatabaseRoleTest).
CREATE ROLE agendai_owner LOGIN PASSWORD 'owner-test' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
CREATE ROLE agendai_app   LOGIN PASSWORD 'app-test'   NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
CREATE ROLE agendai_role_api NOLOGIN;
CREATE ROLE agendai_role_worker NOLOGIN;
GRANT agendai_role_api, agendai_role_worker TO agendai_app;
CREATE ROLE agendai_api_probe    LOGIN PASSWORD 'api-probe-test'    NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS IN ROLE agendai_role_api;
CREATE ROLE agendai_worker_probe LOGIN PASSWORD 'worker-probe-test' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS IN ROLE agendai_role_worker;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
ALTER SCHEMA public OWNER TO agendai_owner;
GRANT USAGE ON SCHEMA public TO agendai_role_api, agendai_role_worker;
ALTER DEFAULT PRIVILEGES FOR ROLE agendai_owner IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO agendai_role_api;
ALTER DEFAULT PRIVILEGES FOR ROLE agendai_owner IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO agendai_role_api;
-- De propósito, SEM tirar o EXECUTE padrão de PUBLIC (o db-init de produção tira, DbInitRolesTest): as funções nascem
-- abertas, como num banco de antes da 3c1, e quem as fecha tem de ser a migração (V12) — WorkerDatabaseRoleTest confere.
-- Extensões criadas pelo superusuário, como em deploy/db-init/02-extensions.sh (o dono não tem CREATE no banco)
CREATE EXTENSION IF NOT EXISTS btree_gist;

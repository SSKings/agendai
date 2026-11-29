#!/usr/bin/env bash
# Papéis do PostgreSQL com privilégio mínimo (ADR-006: a aplicação não ignora o RLS).
#
#   superusuário (POSTGRES_USER)       → só cria o banco e roda este script; a aplicação nunca o usa
#   DATABASE_MIGRATION_USERNAME (dono) → dono do schema e das tabelas; o Flyway migra com ele (DDL)
#   DATABASE_USERNAME (API)            → só SELECT/INSERT/UPDATE/DELETE; não cria, altera nem apaga tabelas
#   DATABASE_WORKER_USERNAME (worker)  → nenhuma tabela de estabelecimento: só as funções dele e a idempotência (3c1)
#
# As permissões das migrações vão para dois papéis de grupo com nome fixo (as migrações não sabem os nomes de login,
# que vêm do ambiente): agendai_role_api e agendai_role_worker. Sem DATABASE_WORKER_USERNAME (desenvolvimento: um
# processo faz tudo), o usuário da API entra nos dois grupos.
#
# A aplicação sem BYPASSRLS é o que faz a 3ª camada do isolamento (RLS) valer: com o superusuário, o RLS seria ignorado.
#
# O entrypoint do postgres roda os scripts de /docker-entrypoint-initdb.d só quando o volume está vazio. Banco já
# existente: rode este script de novo com o compose no ar (idempotente) — antes de subir uma versão que migre.
set -euo pipefail
: "${DATABASE_MIGRATION_USERNAME:?}" "${DATABASE_MIGRATION_PASSWORD:?}" "${DATABASE_USERNAME:?}" "${DATABASE_PASSWORD:?}"
WORKER="${DATABASE_WORKER_USERNAME:-}"
WORKER_PW="${DATABASE_WORKER_PASSWORD:-}"
for name in "$DATABASE_MIGRATION_USERNAME" "$DATABASE_USERNAME" "$WORKER"; do
  case "$name" in
    agendai_role_api | agendai_role_worker)
      echo "$name é o nome de um papel de grupo: use outro nome de login" >&2; exit 1 ;;
  esac
done
if [ "$DATABASE_USERNAME" = "$DATABASE_MIGRATION_USERNAME" ] || [ "$DATABASE_USERNAME" = "$POSTGRES_USER" ]; then
  echo "DATABASE_USERNAME precisa ser diferente do usuário de migração e do superusuário" >&2
  exit 1
fi
if [ -n "$WORKER" ]; then
  if [ "$WORKER" = "$DATABASE_USERNAME" ] || [ "$WORKER" = "$DATABASE_MIGRATION_USERNAME" ] || [ "$WORKER" = "$POSTGRES_USER" ]; then
    echo "DATABASE_WORKER_USERNAME precisa ser diferente dos usuários da API, de migração e do superusuário" >&2
    exit 1
  fi
  [ -n "$WORKER_PW" ] || { echo "defina DATABASE_WORKER_PASSWORD" >&2; exit 1; }
fi

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
     -v owner="$DATABASE_MIGRATION_USERNAME" -v owner_pw="$DATABASE_MIGRATION_PASSWORD" \
     -v app="$DATABASE_USERNAME" -v app_pw="$DATABASE_PASSWORD" -v db="$POSTGRES_DB" \
     -v worker="$WORKER" -v worker_pw="$WORKER_PW" <<'SQL'
-- papéis de grupo (sem login) primeiro: é a eles que as migrações dão permissão
SELECT 'CREATE ROLE agendai_role_api NOLOGIN' WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'agendai_role_api') \gexec
SELECT 'CREATE ROLE agendai_role_worker NOLOGIN' WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'agendai_role_worker') \gexec
ALTER ROLE agendai_role_api NOLOGIN;
ALTER ROLE agendai_role_worker NOLOGIN;

SELECT format('CREATE ROLE %I LOGIN', :'owner') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'owner') \gexec
SELECT format('CREATE ROLE %I LOGIN', :'app')   WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'app') \gexec
ALTER ROLE :"owner" NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'owner_pw';
ALTER ROLE :"app"   NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD :'app_pw';
GRANT agendai_role_api TO :"app";

-- o worker: login próprio no grupo do worker; sem ele, a API faz os dois papéis (um processo só)
SELECT format('CREATE ROLE %I LOGIN', :'worker') WHERE :'worker' <> '' AND NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'worker') \gexec
SELECT format('ALTER ROLE %I NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD %L', :'worker', :'worker_pw')
 WHERE :'worker' <> '' \gexec
SELECT format('GRANT agendai_role_worker TO %I', :'worker') WHERE :'worker' <> '' \gexec
SELECT format('REVOKE agendai_role_worker FROM %I', :'app') WHERE :'worker' <> '' \gexec
SELECT format('GRANT agendai_role_worker TO %I', :'app') WHERE :'worker' = '' \gexec

REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
GRANT CONNECT, TEMPORARY ON DATABASE :"db" TO :"owner";
GRANT CONNECT ON DATABASE :"db" TO agendai_role_api, agendai_role_worker;

REVOKE ALL ON SCHEMA public FROM PUBLIC;
ALTER SCHEMA public OWNER TO :"owner";
GRANT USAGE ON SCHEMA public TO agendai_role_api, agendai_role_worker;

-- tabelas e sequências que já existem (banco antigo) passam para o dono
SELECT format('ALTER TABLE public.%I OWNER TO %I', tablename, :'owner') FROM pg_tables WHERE schemaname = 'public' \gexec
SELECT format('ALTER SEQUENCE public.%I OWNER TO %I', sequencename, :'owner') FROM pg_sequences
 WHERE schemaname = 'public' AND NOT EXISTS (
   SELECT 1 FROM pg_depend d JOIN pg_class c ON c.oid = d.objid
    WHERE c.relname = sequencename AND d.deptype IN ('a', 'i')) \gexec
-- até a 3b2 a DML ia direto para o login da API: passa para o grupo (só onde o login tinha — tabela que as migrações
-- deixaram só para o dono, como reminders_sent, continua sem a API) e sai do login
SELECT format('GRANT SELECT, INSERT, UPDATE, DELETE ON public.%I TO agendai_role_api', c.relname)
  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
 WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p')
   AND EXISTS (SELECT 1 FROM aclexplode(c.relacl) a WHERE a.grantee = :'app'::regrole::oid) \gexec
SELECT format('GRANT USAGE, SELECT ON SEQUENCE public.%I TO agendai_role_api', c.relname)
  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
 WHERE n.nspname = 'public' AND c.relkind = 'S'
   AND EXISTS (SELECT 1 FROM aclexplode(c.relacl) a WHERE a.grantee = :'app'::regrole::oid) \gexec
REVOKE ALL ON ALL TABLES IN SCHEMA public FROM :"app";
REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM :"app";
-- histórico de migrações: só o dono (banco antigo; num banco novo o Flyway cria a tabela depois, ver README)
SELECT 'REVOKE ALL ON public.flyway_schema_history FROM agendai_role_api'
 WHERE to_regclass('public.flyway_schema_history') IS NOT NULL \gexec
-- tabela que uma migração deu ao worker (a idempotência, V12) não é da API: o GRANT ON ALL TABLES acima não a devolve
SELECT format('REVOKE ALL ON public.%I FROM agendai_role_api', c.relname)
  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
 WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p')
   AND EXISTS (SELECT 1 FROM aclexplode(c.relacl) a WHERE a.grantee = 'agendai_role_worker'::regrole::oid) \gexec

-- o que o Flyway criar daqui para frente: DML para a API (o worker só ganha o que uma migração der a ele)
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner" IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO agendai_role_api;
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner" IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO agendai_role_api;
-- até a 3b2 a DML ia direto para o login da API: os privilégios padrão antigos saem (a permissão vem do grupo)
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner" IN SCHEMA public REVOKE ALL ON TABLES FROM :"app";
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner" IN SCHEMA public REVOKE ALL ON SEQUENCES FROM :"app";
-- função nova não nasce executável por todos: cada migração dá EXECUTE a quem usa (V12). Sem IN SCHEMA de propósito:
-- o EXECUTE de PUBLIC é um padrão global, que um REVOKE restrito ao schema não desfaz.
ALTER DEFAULT PRIVILEGES FOR ROLE :"owner" REVOKE EXECUTE ON FUNCTIONS FROM PUBLIC;
SQL
echo "papéis do banco configurados: dono=$DATABASE_MIGRATION_USERNAME, API=$DATABASE_USERNAME, worker=${WORKER:-(a própria API)}"

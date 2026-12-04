#!/usr/bin/env bash
# Usuário das cópias de segurança (ADR-019): só LÊ — pg_read_all_data e BYPASSRLS (o pg_dump precisa ver as linhas de
# todos os estabelecimentos; com o RLS ele se recusa a copiar pela metade). Não escreve, não cria nada, não é
# superusuário. Só o serviço "backup" recebe a senha, na rede interna.
# Idempotente; banco já existente: rode os scripts deste diretório de novo (ver 02-extensions.sh).
set -euo pipefail
# Sem DATABASE_BACKUP_USERNAME (o banco de dev, backend/compose.yaml): nada a fazer. Na produção o compose o exige.
if [ -z "${DATABASE_BACKUP_USERNAME:-}" ]; then
  echo "sem usuário das cópias de segurança (desenvolvimento): pulado"
  exit 0
fi
: "${DATABASE_BACKUP_PASSWORD:?defina DATABASE_BACKUP_PASSWORD}"
for other in "$POSTGRES_USER" "${DATABASE_MIGRATION_USERNAME:-}" "${DATABASE_USERNAME:-}" "${DATABASE_WORKER_USERNAME:-}" \
             agendai_role_api agendai_role_worker; do
  if [ "$DATABASE_BACKUP_USERNAME" = "$other" ]; then
    echo "DATABASE_BACKUP_USERNAME precisa ser diferente dos outros usuários do banco" >&2
    exit 1
  fi
done
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
     -v backup="$DATABASE_BACKUP_USERNAME" -v backup_pw="$DATABASE_BACKUP_PASSWORD" -v db="$POSTGRES_DB" <<'SQL'
SELECT format('CREATE ROLE %I LOGIN', :'backup') WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'backup') \gexec
ALTER ROLE :"backup" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION BYPASSRLS PASSWORD :'backup_pw';
GRANT pg_read_all_data TO :"backup";
GRANT CONNECT ON DATABASE :"db" TO :"backup";
SQL
echo "usuário das cópias de segurança configurado: $DATABASE_BACKUP_USERNAME (só leitura)"

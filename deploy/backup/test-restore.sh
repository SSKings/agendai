#!/usr/bin/env bash
# Teste da cópia de segurança e do roteiro de restauração (CI, job "Produção"; ADR-019; operacao.md). Com a pilha de
# produção no ar e com dados (depois do E2E), API, worker e nginx parados:
#   1. o serviço backup está saudável e o usuário dele só lê;
#   2. uma cópia nova sai cifrada (cabeçalho do age; o pg_restore não a lê sem a chave), com o sha256 certo;
#   3. restaurada (chave privada pela entrada padrão, como no roteiro) num banco vazio, é igual ao original: linhas de
#      cada tabela, políticas do RLS, funções, gatilhos, restrições, índices e permissões;
#   4. o roteiro até o fim: o banco restaurado toma o lugar do original, db-init de novo, a pilha sobe (o migrate
#      aceita o histórico), os papéis conferem e o E2E passa de novo.
# Uso: test-restore.sh ARQUIVO_DA_CHAVE_PRIVADA   (variáveis do .env.prod no ambiente; PROJECT e URL como no CI)
set -euo pipefail
KEY=${1:?uso: test-restore.sh ARQUIVO_DA_CHAVE_PRIVADA}
chmod 600 "$KEY"   # como a do age-keygen: o container não a lê do disco, só pela entrada padrão
compose() { docker compose -p "$PROJECT" -f deploy/docker-compose.prod.yml -f deploy/docker-compose.ci.yml --env-file deploy/.env.prod "$@"; }
admin() { compose exec -T db psql -v ON_ERROR_STOP=1 -qAt -U "$DATABASE_ADMIN_USERNAME" "$@"; }
fail() { echo "::error::$*"; exit 1; }
B=$DATABASE_BACKUP_USERNAME

compose exec -T backup /usr/local/bin/backup.sh health || fail "o serviço backup não fez a primeira cópia"
# só leitura: nenhuma escrita em tabela ou sequência, fora dos grupos da aplicação, sem privilégio de administração
bad=$(admin -d "$DATABASE_NAME" -v b="$B" <<'SQL'
SELECT string_agg(c.relname, ', ') FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
 WHERE n.nspname = 'public' AND (c.relkind IN ('r', 'p') AND has_table_privilege(:'b', c.oid, 'INSERT,UPDATE,DELETE,TRUNCATE')
                                 OR c.relkind = 'S' AND has_sequence_privilege(:'b', c.oid, 'UPDATE'));
SQL
)
[ -z "$bad" ] || fail "o usuário das cópias escreve em: $bad"
priv=$(admin -d "$DATABASE_NAME" -v b="$B" <<'SQL'
SELECT rolsuper OR rolcreaterole OR rolcreatedb OR rolreplication OR NOT rolbypassrls
       OR pg_has_role(:'b', 'agendai_role_api', 'MEMBER') OR pg_has_role(:'b', 'agendai_role_worker', 'MEMBER')
       OR pg_has_role(:'b', 'pg_write_all_data', 'MEMBER')
  FROM pg_roles WHERE rolname = :'b';
SQL
)
[ "$priv" = f ] || fail "o usuário das cópias tem privilégio a mais (ou a menos: sem BYPASSRLS a cópia sai parcial)"

out=$(compose exec -T backup /usr/local/bin/backup.sh once)
echo "$out"
name=$(sed -n 's/^cópia de segurança pronta: \([^ ]*\) .*/\1/p' <<<"$out")
[ -n "$name" ] || fail "a cópia não saiu"
file=/backups/$name
compose exec -T backup head -c 21 "$file" | grep -q '^age-encryption.org/v1' || fail "a cópia não está cifrada"
if compose exec -T backup pg_restore --list "$file" >/dev/null 2>&1; then fail "a cópia abre sem a chave"; fi
compose exec -T -w /backups backup sha256sum -c "$name.sha256" >/dev/null || fail "sha256 da cópia não confere"

admin -d postgres -c "DROP DATABASE IF EXISTS agendai_restaurado" -c "CREATE DATABASE agendai_restaurado"
compose run --rm --no-deps -T -e PGUSER="$DATABASE_ADMIN_USERNAME" -e PGPASSWORD="$DATABASE_ADMIN_PASSWORD" \
  backup restore "$file" agendai_restaurado < "$KEY"

# a mesma consulta nos dois bancos; permissões normalizadas (a ordem das entradas e a permissão padrão escrita ou
# implícita não importam)
fingerprint() {
  admin -d "$1" <<'SQL'
SELECT format('SELECT %L, count(*), md5(coalesce(string_agg(t::text, %L ORDER BY t::text), %L)) FROM public.%I t',
              'linhas ' || c.relname, '|', '', c.relname)
  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
 WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p') ORDER BY c.relname \gexec
SELECT 'política', tablename, policyname, cmd, roles::text, qual, with_check FROM pg_policies WHERE schemaname = 'public' ORDER BY 2, 3;
SELECT 'função', p.oid::regprocedure::text, p.prosecdef, p.proconfig::text, md5(p.prosrc),
       (SELECT string_agg(a.grantee::regrole::text || ':' || a.privilege_type, ',' ORDER BY a.grantee::regrole::text, a.privilege_type)
          FROM aclexplode(coalesce(p.proacl, acldefault('f'::"char", p.proowner))) a)
  FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace WHERE n.nspname = 'public' ORDER BY 2;
SELECT 'tabela', c.relname, c.relkind, c.relrowsecurity, pg_get_userbyid(c.relowner),
       (SELECT string_agg(a.grantee::regrole::text || ':' || a.privilege_type, ',' ORDER BY a.grantee::regrole::text, a.privilege_type)
          FROM aclexplode(coalesce(c.relacl, acldefault(CASE c.relkind WHEN 'S' THEN 's' ELSE 'r' END::"char", c.relowner))) a)
  FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
 WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'S', 'v') ORDER BY 2;
SELECT 'gatilho', tgrelid::regclass::text, tgname, pg_get_triggerdef(oid) FROM pg_trigger WHERE NOT tgisinternal ORDER BY 2, 3;
-- restrições e índices pela estrutura (o texto da definição muda ao ser reinterpretado: parênteses e conversões
-- equivalentes); a expressão de cada uma é conferida por funcionar — o E2E roda sobre o banco restaurado
SELECT 'restrição', conrelid::regclass::text, conname, contype, conkey::text, confrelid::regclass::text, confkey::text,
       confdeltype, condeferrable, (conexclop IS NOT NULL) FROM pg_constraint
 WHERE connamespace = 'public'::regnamespace ORDER BY 2, 3;
SELECT 'índice', i.indrelid::regclass::text, i.indexrelid::regclass::text, i.indkey::text, i.indisunique,
       am.amname, i.indpred IS NOT NULL FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid JOIN pg_am am ON am.oid = c.relam
 WHERE c.relnamespace = 'public'::regnamespace ORDER BY 2, 3;
SELECT 'padrão', pg_get_userbyid(defaclrole), defaclobjtype, defaclnamespace::regnamespace::text,
       (SELECT string_agg(a.grantee::regrole::text || ':' || a.privilege_type, ',' ORDER BY a.grantee::regrole::text, a.privilege_type) FROM aclexplode(defaclacl) a)
  FROM pg_default_acl ORDER BY 2, 3, 4;
SELECT 'schema', pg_get_userbyid(nspowner),
       (SELECT string_agg(a.grantee::regrole::text || ':' || a.privilege_type, ',' ORDER BY a.grantee::regrole::text, a.privilege_type) FROM aclexplode(nspacl) a)
  FROM pg_namespace WHERE nspname = 'public';
SQL
}
fingerprint "$DATABASE_NAME" > ../fp-original.txt
fingerprint agendai_restaurado > ../fp-restaurado.txt
checks=$(grep -c '' ../fp-original.txt)
accounts=$(grep '^linhas users|' ../fp-original.txt | cut -d'|' -f2)
[ "${accounts:-0}" -gt 0 ] || fail "o banco original não tem dados: o teste não provaria nada"
grep -q '^gatilho|memberships|memberships_keep_owner|' ../fp-original.txt || fail "a conferência não viu os gatilhos"
diff ../fp-original.txt ../fp-restaurado.txt || fail "o banco restaurado difere do original"
rm -f ../fp-original.txt ../fp-restaurado.txt
echo "cópia restaurada igual ao original: $checks linhas de conferência ($accounts contas)"

# o roteiro até o fim (operacao.md, "Restaurar"): troca, db-init, sobe, confere
compose stop backup
admin -d postgres -v db="$DATABASE_NAME" <<'SQL'
DROP DATABASE :"db" WITH (FORCE);
ALTER DATABASE agendai_restaurado RENAME TO :"db";
SQL
compose exec -T db sh -c 'for f in /docker-entrypoint-initdb.d/*.sh; do bash "$f" || exit 1; done' >/dev/null
compose up -d --wait --wait-timeout 300
compose exec -T db psql -v ON_ERROR_STOP=1 -U "$DATABASE_ADMIN_USERNAME" -d "$DATABASE_NAME" \
  -c "SET agendai.check_app = '$DATABASE_USERNAME'; SET agendai.check_worker = '$DATABASE_WORKER_USERNAME'; SET agendai.check_backup = '$B';" \
  -f - < deploy/check-roles.sql
sleep 61   # o nginx limita cadastro/login a 10 por minuto por IP
MAILPIT_URL=http://127.0.0.1:18025 python3 deploy/e2e-smoke.py "$URL" | tail -1
echo "roteiro de restauração: pilha de pé sobre o banco restaurado"

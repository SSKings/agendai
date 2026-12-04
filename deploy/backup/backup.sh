#!/bin/sh
# Cópias de segurança cifradas do banco (ADR-019; operacao.md, "Cópias de segurança").
#
#   backup.sh loop                → uma cópia agora e depois a cada BACKUP_EVERY_SECONDS (padrão 6 h); é o serviço.
#                                   Falhou (banco reiniciando)? Tenta de novo em 1 min, dobrando até o intervalo
#   backup.sh once                → uma cópia agora (antes de um deploy arriscado, ou no teste do CI)
#   backup.sh health              → ok se a cópia mais nova tem menos de 2 intervalos (o healthcheck do compose)
#   backup.sh restore ARQ [BANCO] → decifra com a chave PRIVADA lida da ENTRADA PADRÃO (nunca fica no disco do
#                                   servidor) e restaura num banco VAZIO (padrão PGDATABASE), numa transação só
#
# A cópia: pg_dump em formato próprio (comprimido) → age com a chave pública (BACKUP_AGE_RECIPIENT) → arquivo .part,
# renomeado só no fim (um arquivo agendai-*.dump.age está sempre inteiro), com o sha256 ao lado (para conferir a cópia
# tirada da máquina). Apaga as de mais de BACKUP_KEEP_DAYS dias (padrão 14) só depois de uma cópia nova dar certo: com
# o banco fora do ar, as antigas ficam.
set -eu
set -o pipefail
DIR=/backups
EVERY=${BACKUP_EVERY_SECONDS:-21600}
KEEP_DAYS=${BACKUP_KEEP_DAYS:-14}

once() {
  : "${BACKUP_AGE_RECIPIENT:?defina BACKUP_AGE_RECIPIENT (a chave pública do age)}"
  ts=$(date -u +%Y%m%dT%H%M%SZ)
  part="$DIR/.agendai-$ts.part"
  file="$DIR/agendai-$ts.dump.age"
  umask 077
  rm -f "$DIR"/.agendai-*.part            # restos de uma cópia interrompida
  # --lock-wait-timeout: não fica na fila atrás de uma migração (nem a segura); tenta de novo depois
  if pg_dump --format=custom --no-password --lock-wait-timeout=60s \
       | age --encrypt --recipient "$BACKUP_AGE_RECIPIENT" > "$part"; then
    mv "$part" "$file"
    (cd "$DIR" && sha256sum "$(basename "$file")" > "$(basename "$file").sha256")
    find "$DIR" -maxdepth 1 -name 'agendai-*.dump.age*' -mtime +"$KEEP_DAYS" -delete
    echo "cópia de segurança pronta: $(basename "$file") ($(wc -c < "$file") bytes)"
  else
    rm -f "$part"
    echo "cópia de segurança FALHOU" >&2
    return 1
  fi
}

case "${1:-loop}" in
  once) once ;;
  loop)
    retry=60
    while true; do
      if once; then
        retry=60
        sleep "$EVERY"
      else
        sleep "$retry"
        retry=$(( retry * 2 > EVERY ? EVERY : retry * 2 ))
      fi
    done ;;
  health)
    minutes=$(( EVERY * 2 / 60 + 5 ))
    [ -n "$(find "$DIR" -maxdepth 1 -name 'agendai-*.dump.age' -mmin -"$minutes" | head -1)" ] ;;
  restore)
    file=${2:?uso: backup.sh restore ARQUIVO [BANCO] < chave-privada}
    age --decrypt --identity /dev/stdin "$file" \
      | pg_restore --exit-on-error --single-transaction --no-password --dbname "${3:-$PGDATABASE}"
    echo "restaurado: $(basename "$file") → ${3:-$PGDATABASE}" ;;
  *) echo "uso: backup.sh loop|once|health|restore ARQUIVO [BANCO]" >&2; exit 2 ;;
esac

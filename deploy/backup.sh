#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
: "${BACKUP_DIR:?Indica el directorio externo de respaldos}"
: "${AGE_RECIPIENT:?Indica la clave pública age del destinatario}"
mkdir -p -- "$BACKUP_DIR"
name="$BACKUP_DIR/nexo-$(date -u +%Y%m%dT%H%M%SZ).sql.gz.age"
docker compose exec -T db sh -ec 'MYSQL_PWD="$MYSQL_PASSWORD" mysqldump --user="$MYSQL_USER" --single-transaction --no-tablespaces --set-gtid-purged=OFF --skip-lock-tables "$MYSQL_DATABASE"' \
    | gzip -c | age -r "$AGE_RECIPIENT" -o "$name.partial"
mv -- "$name.partial" "$name"
printf "Respaldo creado en %s\n" "$name"

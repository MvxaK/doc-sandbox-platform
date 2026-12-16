#!/usr/bin/env bash
set -e

CONN_URL="$1"
DB_NAME="${POSTGRES_DB:-doc_sandbox}"

psql "$CONN_URL" -tc "SELECT 1 FROM pg_database WHERE datname = '$DB_NAME'" | grep -q 1 \
  || psql "$CONN_URL" -c "CREATE DATABASE \"$DB_NAME\";"

for f in /docker-entrypoint-initdb.d/*.sql; do
  if [ -f "$f" ]; then
    psql -U postgres -d "$DB_NAME" -v ON_ERROR_STOP=1 -f "$f"
  fi
done
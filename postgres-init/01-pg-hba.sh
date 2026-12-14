#!/usr/bin/env bash
set -euo pipefail

HBA_FILE="$PGDATA/pg_hba.conf"
RULE="host replication ${REPLICATOR_USER} 0.0.0.0/0 scram-sha-256"

if ! grep -Fq "$RULE" "$HBA_FILE"; then
    echo "$RULE" >> "$HBA_FILE"
    pg_ctl -D "$PGDATA" reload
fi
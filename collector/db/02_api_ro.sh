#!/bin/sh
# Ruolo di sola lettura per l'API della dashboard (compose.dashboard.yml). Gira solo al primo
# avvio del database eventi (volume vuoto), come lo schema.
# api_ro legge eventi, allarmi, sessioni, trappole e il catalogo degli honeytoken SENZA il valore;
# non può scrivere niente e non vede trap_tokens (le impronte dei token delle trappole).
# Senza API_DB_PASSWORD il ruolo non si crea: il collettore e le sue prove non ne hanno bisogno.
set -eu
if [ -z "${API_DB_PASSWORD:-}" ]; then
  echo "API_DB_PASSWORD vuota: ruolo api_ro non creato (serve solo all'API della dashboard)"
  exit 0
fi
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" -v pw="$API_DB_PASSWORD" <<'SQL'
CREATE ROLE api_ro LOGIN PASSWORD :'pw' CONNECTION LIMIT 20;
ALTER ROLE api_ro SET default_transaction_read_only = on;
GRANT CONNECT ON DATABASE decoy_events TO api_ro;
GRANT USAGE ON SCHEMA public TO api_ro;
GRANT SELECT ON events TO api_ro;
GRANT SELECT ON alarms TO api_ro;
GRANT SELECT ON sessions TO api_ro;
GRANT SELECT ON traps TO api_ro;
-- honeytokens: tutte le colonne TRANNE value; trap_tokens: niente
GRANT SELECT (honeytoken_id, type, placed_in, revoked, created_at) ON honeytokens TO api_ro;
SQL
echo "ruolo api_ro creato (sola lettura)"

#!/bin/sh
# Ruolo di sola lettura per l'API della dashboard (compose.dashboard.yml).
#
# Sta in una sottocartella perché tests/collector/db-schema.sh monta collector/db come
# /docker-entrypoint-initdb.d: PostgreSQL al primo avvio esegue gli script lì, non nelle sottocartelle.
#
# Lo esegue il servizio una tantum "api-db-role" prima dell'API, collegandosi al database eventi
# come proprietario (variabili PGHOST, PGUSER, PGDATABASE, PGPASSWORD). Si può ripetere quante
# volte si vuole: crea api_ro se manca e ogni volta riallinea password, limite di connessioni e
# permessi. Così funziona anche su un database eventi creato prima che esistesse l'API (volume
# già pieno), e una nuova API_DB_PASSWORD nel .env vale al primo avvio successivo.
#
# api_ro legge eventi, allarmi, sessioni, trappole e il catalogo degli honeytoken SENZA il valore;
# non può scrivere niente e non vede trap_tokens (le impronte dei token delle trappole).
set -eu
: "${API_DB_PASSWORD:?API_DB_PASSWORD vuota: imposta API_DB_PASSWORD nel .env}"

# il database può essere ancora in avvio: si aspetta al massimo 60 secondi
i=0
until pg_isready -q; do
  i=$((i + 1))
  [ "$i" -le 60 ] || { echo "il database eventi non risponde" >&2; exit 1; }
  sleep 1
done

psql -v ON_ERROR_STOP=1 -q -v pw="$API_DB_PASSWORD" <<'SQL'
DO $$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'api_ro') THEN
    CREATE ROLE api_ro;
  END IF;
END
$$;
ALTER ROLE api_ro WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE CONNECTION LIMIT 20 PASSWORD :'pw';
ALTER ROLE api_ro SET default_transaction_read_only = on;
GRANT CONNECT ON DATABASE decoy_events TO api_ro;
GRANT USAGE ON SCHEMA public TO api_ro;
GRANT SELECT ON events, alarms, sessions, traps TO api_ro;
-- honeytokens: tutte le colonne TRANNE value. La REVOKE toglie anche un eventuale permesso su
-- tutta la tabella dato in passato; trap_tokens: niente
REVOKE ALL ON honeytokens, trap_tokens FROM api_ro;
GRANT SELECT (honeytoken_id, type, placed_in, revoked, created_at) ON honeytokens TO api_ro;
SQL
echo "ruolo api_ro pronto (sola lettura)"

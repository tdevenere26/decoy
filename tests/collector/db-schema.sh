#!/usr/bin/env bash
# Prova del database eventi (passo 2 di Libera, con le correzioni del passo 8 di Teodora).
#  1. lo schema si crea da zero, da solo, all'avvio di un PostgreSQL vuoto;
#  2. ci sono le 4 trappole e i 4 honeytoken del catalogo, nessun valore segreto salvato;
#  3. i 4 esempi di schemas/examples entrano nel database;
#  4. il database respinge trappole e honeytoken sconosciuti e trap_id troppo lunghi.
# Il container non ha rete (--network none) e la cartella collector/db è montata in sola lettura.
# Uso: bash tests/collector/db-schema.sh   (dalla cartella principale del progetto)
set -euo pipefail

cd "$(dirname "$0")/../.."
NAME="decoy-test-eventsdb-$$"
FAILS=0
ok()   { echo "[OK]   $*"; }
fail() { echo "[FAIL] $*"; FAILS=$((FAILS + 1)); }
cleanup() { docker rm -f "$NAME" >/dev/null 2>&1 || true; }
trap cleanup EXIT

docker run -d --name "$NAME" --network none \
  -e POSTGRES_DB=decoy_events -e POSTGRES_PASSWORD="prova-$$-solo-test" \
  -v "$PWD/collector/db:/docker-entrypoint-initdb.d:ro" \
  postgres:17 >/dev/null

# Pronto solo quando risponde su TCP: durante l'inizializzazione PostgreSQL ascolta solo sul
# socket locale, quindi un "pronto" via socket arriverebbe prima che lo schema esista.
psql_db() { docker exec -i "$NAME" psql -h 127.0.0.1 -U postgres -d decoy_events -v ON_ERROR_STOP=1 -qAt "$@"; }
for _ in $(seq 1 60); do
  if psql_db -c 'SELECT 1' >/dev/null 2>&1; then break; fi
  sleep 1
done
if ! psql_db -c 'SELECT 1' >/dev/null 2>&1; then
  docker logs "$NAME" 2>&1 | tail -20
  echo "[FAIL] il database eventi non è partito"; exit 1
fi
if docker logs "$NAME" 2>&1 | grep -q 'ERROR'; then
  docker logs "$NAME" 2>&1 | grep -B2 -A2 'ERROR'
  fail "errori durante la creazione dello schema"
else
  ok "schema creato da zero all'avvio, senza errori"
fi

tables=$(psql_db -c "SELECT string_agg(table_name, ',' ORDER BY table_name) FROM information_schema.tables WHERE table_schema = 'public'")
if [ "$tables" = "alarms,events,honeytokens,sessions,trap_tokens,traps" ]; then
  ok "tabelle: $tables"
else
  fail "tabelle attese alarms,events,honeytokens,sessions,trap_tokens,traps; trovate: $tables"
fi

traps=$(psql_db -c "SELECT string_agg(trap_id || ':' || trap_type, ',' ORDER BY trap_id) FROM traps")
if [ "$traps" = "db-01:db,git-01:git,ssh-01:ssh,web-01:web" ]; then
  ok "trappole: $traps"
else
  fail "trappole inattese: $traps"
fi

tokens=$(psql_db -c "SELECT string_agg(honeytoken_id || '@' || placed_in, ' ' ORDER BY honeytoken_id) FROM honeytokens WHERE value IS NULL")
expected="HT-01@web-01:/documenti/accesso-db-backup.txt HT-02@git-01:infra/deploy-pipeline HT-03@ssh-01:/opt/backup/backup.conf HT-04@web-01:/documenti/accesso-server-backup.txt"
if [ "$tokens" = "$expected" ]; then
  ok "catalogo honeytoken con le posizioni vere e nessun valore salvato"
else
  fail "catalogo honeytoken inatteso: $tokens"
fi

for f in schemas/examples/*.json; do
  if out=$(psql_db -v ev="$(cat "$f")" < tests/collector/inserisci-evento.sql 2>&1); then
    ok "esempio inserito: $f"
  else
    fail "esempio respinto: $f -> $out"
  fi
done

n=$(psql_db -c "SELECT count(*) FROM events")
sess=$(psql_db -c "SELECT count(*) FROM sessions WHERE session_id = 'ssh-3f9a1c2e' AND trap_id = 'ssh-01'")
ht=$(psql_db -c "SELECT honeytoken_id FROM events WHERE event_type = 'honeytoken_used'")
if [ "$n" = 4 ] && [ "$sess" = 1 ] && [ "$ht" = "HT-03" ]; then
  ok "4 eventi salvati, sessione SSH creata, uso di HT-03 collegato al catalogo"
else
  fail "dopo gli inserimenti: eventi=$n sessione_ssh=$sess honeytoken=$ht"
fi

# Ogni caso deve essere RESPINTO dal database.
reject() {
  local why="$1" sql="$2"
  if psql_db -c "$sql" >/dev/null 2>&1; then
    fail "accettato ma doveva essere respinto: $why"
  else
    ok "respinto: $why"
  fi
}
base="'44444444-4444-4444-8444-44444444444%s', now(), '%s', 'web', 'page_view', '172.28.0.10', %s, '{}'"
reject "trappola che non esiste" \
  "INSERT INTO events(event_id, timestamp_, trap_id, trap_type, event_type, source_ip, honeytoken_id, details) VALUES ($(printf "$base" 1 web-02 NULL))"
reject "trap_id di 12 caratteri (vecchio esempio web-panel-01)" \
  "INSERT INTO events(event_id, timestamp_, trap_id, trap_type, event_type, source_ip, honeytoken_id, details) VALUES ($(printf "$base" 2 web-panel-01 NULL))"
reject "honeytoken che non è nel catalogo" \
  "INSERT INTO events(event_id, timestamp_, trap_id, trap_type, event_type, source_ip, honeytoken_id, details) VALUES ($(printf "$base" 3 web-01 "'HT-99'"))"
reject "stesso event_id inserito due volte" \
  "INSERT INTO events(event_id, timestamp_, trap_id, trap_type, event_type, source_ip, details) VALUES ('11111111-1111-4111-8111-111111111111', now(), 'web-01', 'web', 'page_view', '172.28.0.10', '{}')"
reject "tipo di trappola mal scritto" \
  "INSERT INTO traps(trap_id, trap_type) VALUES ('ftp-02', 'FTP server')"
# RF2: un tipo di trappola nuovo non richiede di cambiare lo schema
if psql_db -c "INSERT INTO traps(trap_id, trap_type) VALUES ('ftp-01', 'ftp')" >/dev/null 2>&1; then
  ok "accettato: tipo di trappola nuovo (ftp) senza cambiare lo schema"
else
  fail "un tipo di trappola nuovo (ftp) è respinto dal database"
fi

echo
if [ "$FAILS" -eq 0 ]; then
  echo "PASS"
else
  echo "FAIL ($FAILS)"; exit 1
fi

#!/usr/bin/env bash
# Prova end-to-end di API e dashboard (compose.dashboard.yml, Arianna): accesso, sola lettura,
# confini di rete.
#  1. la dashboard risponde su 127.0.0.1 e inoltra /api/ all'API;
#  2. senza login l'API risponde 401, con il login restituisce gli eventi (RS4);
#  3. un evento salvato nel database compare nella risposta dell'API;
#  4. il ruolo api_ro con cui l'API legge il database non può scrivere né leggere i token delle
#     trappole o il valore degli honeytoken;
#  5. API e dashboard non sono su mgmt-net, e dalla rete delle esche non si raggiungono né si
#     risolvono;
#  6. il ruolo api_ro si prepara anche su un database eventi creato prima della dashboard
#     (laboratorio già esistente), il servizio che lo prepara si può ripetere e una nuova
#     API_DB_PASSWORD vale al riavvio.
# Progetto Compose separato ("decoy-e2e-dash", sottorete .11, porta 13000): non tocca il laboratorio.
# Uso:  bash tests/e2e/dashboard.sh   (KEEP=1 per lasciarlo acceso, SKIP_BUILD=1 se già costruito)
set -euo pipefail
cd "$(dirname "$0")/../.."

export COMPOSE_PROJECT_NAME=decoy-e2e-dash
export SSH_BACKEND_SUBNET=10.89.11.0/29 SSH_TRAP_BACKEND_IP=10.89.11.2
export DASHBOARD_PORT=13000
export EVENTS_DB_PASSWORD="dash-ev-$RANDOM$RANDOM" API_DB_PASSWORD="dash-api-$RANDOM$RANDOM"
export DECOY_API_USER=operatore DECOY_API_PASSWORD="dash-ui-$RANDOM$RANDOM"
DC="docker compose --env-file .env.example -f docker-compose.yml -f compose.dashboard.yml"
URL="http://127.0.0.1:$DASHBOARD_PORT"
ok()   { echo "  [OK]   $*"; }
fail() { echo "  [FAIL] $*"; $DC logs --tail=20 api dashboard events-db; exit 1; }
cleanup() { [[ "${KEEP:-0}" == 1 ]] || $DC --profile tools down -v >/dev/null 2>&1; }
trap cleanup EXIT
sql() { $DC exec -T events-db psql -U collector -d decoy_events -tAc "$1"; }
as_api_ro() { $DC exec -T -e PGPASSWORD="$API_DB_PASSWORD" events-db psql -h 127.0.0.1 -U api_ro -d decoy_events -tAc "$1" 2>&1; }
# Dentro il container del database 127.0.0.1 è "trust" (immagine ufficiale): la password lì non
# conta. Per provare la password ci si collega dalla rete, da events-net, come fa l'API.
api_ro_net() { # password query
  $DC run --rm -T --no-deps --entrypoint psql -e PGPASSWORD="$1" api-db-role \
    -h events-db -U api_ro -d decoy_events -tAc "$2" 2>&1 | grep -v '^ *Container ' || true
}

echo "== Avvio di database eventi, API e dashboard (progetto $COMPOSE_PROJECT_NAME)"
[[ "${SKIP_BUILD:-0}" == 1 ]] || $DC build -q events-db api dashboard
# Come un laboratorio già esistente: il database eventi parte prima, SENZA il file della
# dashboard, e crea il suo volume; api_ro non esiste ancora.
docker compose --env-file .env.example up -d events-db >/dev/null
for _ in $(seq 1 30); do sql 'SELECT 1' >/dev/null 2>&1 && break; sleep 1; done
[[ "$(sql "SELECT count(*) FROM pg_roles WHERE rolname = 'api_ro'")" == 0 ]] \
  || fail "prova non valida: api_ro esiste già prima della dashboard"
$DC up -d events-db api dashboard >/dev/null
code=""
for _ in $(seq 1 60); do
  code=$(curl -s -o /dev/null -w '%{http_code}' -u "$DECOY_API_USER:$DECOY_API_PASSWORD" "$URL/api/traps" || true)
  [[ "$code" == 200 ]] && break
  sleep 2
done
[[ "$code" == 200 ]] || fail "l'API non risponde attraverso la dashboard (ultimo codice: $code)"
ok "dashboard e API pronte"

echo "== 1. La dashboard risponde sul computer, solo su 127.0.0.1"
grep -qi '<div id="root"' <<<"$(curl -s "$URL/")" || fail "la pagina della dashboard non contiene l'applicazione"
published=$($DC port dashboard 8080)
[[ "$published" == "127.0.0.1:$DASHBOARD_PORT" ]] || fail "porta pubblicata non solo in locale: $published"
ok "pagina servita, porta pubblicata solo su $published"

echo "== 2. Login dell'API (RS4)"
[[ "$(curl -s -o /dev/null -w '%{http_code}' "$URL/api/events")" == 401 ]] || fail "senza login l'API non risponde 401"
WRONG_PW="altra-$RANDOM"
[[ "$(curl -s -o /dev/null -w '%{http_code}' -u "$DECOY_API_USER:$WRONG_PW" "$URL/api/events")" == 401 ]] \
  || fail "con la password sbagliata l'API non risponde 401"
ok "senza login o con password sbagliata: 401"

echo "== 3. Un evento del database compare nell'API"
sql "INSERT INTO events(event_id, timestamp_, trap_id, trap_type, event_type, source_ip, details)
     VALUES (gen_random_uuid(), now(), 'web-01', 'web', 'page_view', '10.250.0.9', '{\"prova\":\"dashboard\"}')" >/dev/null
grep -q '10.250.0.9' <<<"$(curl -s -u "$DECOY_API_USER:$DECOY_API_PASSWORD" "$URL/api/events")" \
  || fail "l'evento inserito non compare in /api/events"
ok "/api/events restituisce l'evento salvato"

echo "== 3b. Un evento nuovo arriva da solo entro 3 secondi (RF30, RNF1)"
# il flusso resta aperto 4 secondi e l'evento entra nel database dopo 1: se compare, ci ha messo al massimo 3
STREAM=$(mktemp)
curl -sN --max-time 4 -u "$DECOY_API_USER:$DECOY_API_PASSWORD" "$URL/api/stream" > "$STREAM" & CURL_PID=$!
sleep 1
sql "INSERT INTO events(event_id, timestamp_, trap_id, trap_type, event_type, source_ip, details)
     VALUES (gen_random_uuid(), now(), 'web-01', 'web', 'page_view', '10.250.0.10', '{}')" >/dev/null
wait "$CURL_PID" || true   # 28 = tempo scaduto, è previsto
grep -q '10.250.0.10' "$STREAM" || { rm -f "$STREAM"; fail "l'evento non è arrivato sul flusso entro 3 secondi"; }
rm -f "$STREAM"
ok "l'evento arriva sul flusso SSE entro 3 secondi, senza ricaricare la pagina"

echo "== 4. L'API legge il database in sola lettura"
[[ "$(as_api_ro 'SELECT count(*) FROM events')" =~ ^[0-9]+$ ]] || fail "api_ro non legge gli eventi"
grep -q 'read-only transaction\|permission denied' <<<"$(as_api_ro "DELETE FROM events")" \
  || fail "api_ro ha potuto cancellare eventi"
grep -q 'permission denied' <<<"$(as_api_ro "SELECT * FROM trap_tokens")" || fail "api_ro legge i token delle trappole"
grep -q 'permission denied' <<<"$(as_api_ro "SELECT value FROM honeytokens")" || fail "api_ro legge il valore degli honeytoken"
[[ "$(as_api_ro 'SELECT count(*) FROM honeytokens')" =~ ^[0-9]+$ ]] || fail "api_ro non legge il catalogo degli honeytoken"
ok "api_ro legge eventi e catalogo; non cancella, non vede token delle trappole né valori degli honeytoken"

echo "== 5. Confini di rete"
for svc in api dashboard; do
  nets=$(docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}' "$($DC ps -q $svc)")
  [[ "$nets" != *"_mgmt-net"* && "$nets" != *"_decoy-net"* ]] || fail "$svc è su una rete non prevista: $nets"
done
ok "API e dashboard non sono né su mgmt-net né su decoy-net"
if $DC --profile tools run --rm -T attacker bash -c \
    "getent hosts api || getent hosts dashboard || timeout 3 bash -c 'exec 3<>/dev/tcp/api/8080'" >/dev/null 2>&1; then
  fail "dalla rete delle esche si raggiunge o si risolve l'API o la dashboard"
fi
ok "dalla rete delle esche API e dashboard non si risolvono né si raggiungono"

echo "== 6. Ruolo api_ro su un laboratorio già esistente, ripetibile, password nuova"
[[ "$($DC ps -a --format '{{.Service}} {{.State}} {{.ExitCode}}' | grep '^api-db-role ')" == "api-db-role exited 0" ]] \
  || fail "il servizio api-db-role non è terminato con successo"
$DC run --rm -T api-db-role >/dev/null || fail "api-db-role ripetuto fallisce"
OLD_PW=$API_DB_PASSWORD
API_DB_PASSWORD="dash-api-nuova-$RANDOM$RANDOM"
$DC run --rm -T -e API_DB_PASSWORD="$API_DB_PASSWORD" api-db-role >/dev/null || fail "api-db-role con la password nuova fallisce"
[[ "$(api_ro_net "$API_DB_PASSWORD" 'SELECT 1')" == 1 ]] || fail "la password nuova di api_ro non vale"
grep -q 'password authentication failed' <<<"$(api_ro_net "$OLD_PW" 'SELECT 1')" \
  || fail "la password vecchia di api_ro vale ancora"
grep -q 'permission denied' <<<"$(as_api_ro "SELECT value FROM honeytokens")" || fail "dopo la ripetizione api_ro legge il valore degli honeytoken"
ok "creato su un database già esistente; ripetibile; la password nuova sostituisce la vecchia"

echo "PASS"

#!/usr/bin/env bash
# Prova del collettore nel docker-compose vero (passo 8): immagini, reti, token.
#  1. il collettore parte con il suo database eventi e attiva le 4 sorgenti;
#  2. senza token o con un token sbagliato risponde 401 e non salva nulla;
#  3. le righe di log vere delle quattro esche diventano eventi con l'origine giusta;
#  4. dalla rete delle esche il collettore NON si raggiunge; dalla rete di gestione il database
#     eventi NON si raggiunge (solo il collettore, su events-net);
#  5. cambiando un token nel .env e riavviando, il vecchio token smette di funzionare.
# Progetto Compose separato (decoy-test-col): non tocca il laboratorio.
# Uso: bash tests/collector/compose.sh   (SKIP_BUILD=1 se le immagini sono già costruite)
set -euo pipefail

cd "$(dirname "$0")/../.."
export COMPOSE_PROJECT_NAME=decoy-test-col
# Valori di sola prova (le prove delle esche fanno lo stesso)
export DECOY_USERS="admin:Prova-Col-2026" DB_SUPERUSER_PASSWORD=col-super PANEL_DB_PASSWORD=col-panel
export HT04_SSH_PASSWORD=col-ht04-prova
export HT01_DB_PASSWORD=col-ht01 GIT_DEPLOY_PASSWORD=col-git HT02_CI_DB_PASSWORD=col-ht02 HT03_SSH_DB_PASSWORD=col-ht03
export EVENTS_DB_PASSWORD=col-eventi-prova
export COLLECTOR_TOKEN_WEB=col-web-token-di-prova-000000000000000
export COLLECTOR_TOKEN_SSH=col-ssh-token-di-prova-000000000000000
export COLLECTOR_TOKEN_DB=col-db-token-di-prova-0000000000000000
export COLLECTOR_TOKEN_GIT=col-git-token-di-prova-000000000000000
DC="docker compose"
LOGS=collector/src/test/resources/log-reali
FAILS=0
ok()   { echo "[OK]   $*"; }
fail() { echo "[FAIL] $*"; FAILS=$((FAILS + 1)); }
cleanup() { [[ "${KEEP:-0}" == 1 ]] || $DC --profile tools down -v >/dev/null 2>&1 || true; }
trap cleanup EXIT

[[ "${SKIP_BUILD:-0}" == 1 ]] || $DC --profile tools build -q collector events-db attacker
$DC up -d collector events-db >/dev/null

# client sulla rete di gestione (dove nel laboratorio sta Fluent Bit): stessa immagine
# dell'attaccante di prova, stessi privilegi minimi
mgmt() {
  docker run --rm -i --network "${COMPOSE_PROJECT_NAME}_mgmt-net" --cap-drop ALL \
    --security-opt no-new-privileges:true decoy/attacker "$@"
}
events_sql() { $DC exec -T events-db psql -U collector -d decoy_events -tAc "$1"; }
# corpo come lo invia Fluent Bit: [{"log": "riga"}, ...]
body() { python3 -c 'import json,sys; print(json.dumps([{"log": l.rstrip("\n")} for l in open(sys.argv[1], encoding="utf-8")]))' "$1"; }
post() {  # post TOKEN FILE -> "codice corpo"
  local auth=()
  [[ -n "$1" ]] && auth=(-H "Authorization: Bearer $1")
  body "$2" | mgmt curl -s -o /dev/stdout -w ' %{http_code}' -X POST "${auth[@]+"${auth[@]}"}" \
    -H 'Content-Type: application/json' --data-binary @- http://collector:8080/ingest
}

for _ in $(seq 1 60); do
  [[ "$(mgmt curl -s --max-time 2 http://collector:8080/health 2>/dev/null || true)" == ok ]] && break
  sleep 2
done
if [[ "$(mgmt curl -s --max-time 2 http://collector:8080/health 2>/dev/null || true)" != ok ]]; then
  $DC logs collector events-db | tail -30
  echo "[FAIL] il collettore non è partito"; exit 1
fi
active=$($DC logs collector 2>&1 | grep -o 'sorgenti attive: \[.*\]' | tail -1)
if [[ "$active" == "sorgenti attive: [db-01, git-01, ssh-01, web-01]" ]]; then
  ok "collettore avviato con il database eventi; $active"
else
  fail "sorgenti attive inattese: '$active'"
fi

r=$(post "" $LOGS/web-events.jsonl)
[[ "$r" == *" 401" ]] && ok "senza token: 401" || fail "senza token: $r"
r=$(post "token-inventato-ma-lungo-0000000000000000" $LOGS/web-events.jsonl)
[[ "$r" == *" 401" ]] && ok "token sconosciuto: 401" || fail "token sconosciuto: $r"
n=$(events_sql "SELECT count(*) FROM events")
[[ "$n" == 0 ]] && ok "nessun evento salvato dalle richieste respinte" || fail "eventi salvati senza token: $n"

r=$(post "$COLLECTOR_TOKEN_WEB" $LOGS/web-events.jsonl)
[[ "$r" == '{"accepted":8,"duplicates":0,"ignored":0,"rejected":0} 200' ]] \
  && ok "pannello web: 8 righe vere, 8 eventi" || fail "pannello web: $r"
r=$(post "$COLLECTOR_TOKEN_DB" $LOGS/db-postgres.json)
[[ "$r" == '{"accepted":4,"duplicates":0,"ignored":116,"rejected":0} 200' ]] \
  && ok "database esca: 120 righe vere, 4 eventi (login fallito e HT-01/02/03), 116 ignorate" || fail "database esca: $r"
r=$(post "$COLLECTOR_TOKEN_GIT" $LOGS/git-access.log)
[[ "$r" == '{"accepted":3,"duplicates":0,"ignored":2,"rejected":0} 200' ]] \
  && ok "Gitea: 5 righe vere, 3 eventi" || fail "Gitea: $r"
r=$(post "$COLLECTOR_TOKEN_SSH" $LOGS/ssh-events.jsonl)
[[ "$r" == '{"accepted":7,"duplicates":0,"ignored":0,"rejected":0} 200' ]] \
  && ok "proxy SSH: 7 righe vere (login sbagliato, comando, shell), 7 eventi" || fail "proxy SSH: $r"
r=$(post "$COLLECTOR_TOKEN_WEB" $LOGS/web-events.jsonl)
[[ "$r" == '{"accepted":0,"duplicates":8,"ignored":0,"rejected":0} 200' ]] \
  && ok "stesse righe inviate di nuovo: nessun doppione" || fail "secondo invio: $r"

got=$(events_sql "SELECT string_agg(trap_id || '=' || n, ' ' ORDER BY trap_id) FROM (SELECT trap_id, count(*) n FROM events GROUP BY trap_id) x")
[[ "$got" == "db-01=4 git-01=3 ssh-01=7 web-01=8" ]] && ok "origine nel database: $got" || fail "origine nel database: $got"
got=$(events_sql "SELECT string_agg(honeytoken_id, ' ' ORDER BY honeytoken_id) FROM events WHERE event_type = 'honeytoken_used'")
[[ "$got" == "HT-01 HT-02 HT-03" ]] && ok "usi di honeytoken: $got" || fail "usi di honeytoken: $got"

# reti: l'attaccante (rete delle esche) non vede il collettore; la rete di gestione non vede
# il database eventi
if $DC run --rm -T attacker curl -s --max-time 5 http://collector:8080/health >/dev/null 2>&1; then
  fail "dalla rete delle esche il collettore risponde"
else
  ok "dalla rete delle esche il collettore non si raggiunge"
fi
if mgmt bash -c 'exec 3<>/dev/tcp/events-db/5432' >/dev/null 2>&1; then
  fail "dalla rete di gestione il database eventi risponde"
else
  ok "dalla rete di gestione il database eventi non si raggiunge"
fi

# cambio del token: il vecchio non vale più
OLD=$COLLECTOR_TOKEN_WEB
export COLLECTOR_TOKEN_WEB=col-web-token-NUOVO-0000000000000000000
$DC up -d collector >/dev/null
for _ in $(seq 1 60); do
  [[ "$($DC logs collector 2>&1 | grep -c 'sorgenti attive')" -ge 2 ]] && break
  sleep 2
done
r=$(post "$OLD" $LOGS/web-events.jsonl)
r2=$(post "$COLLECTOR_TOKEN_WEB" $LOGS/web-events.jsonl)
if [[ "$r" == *" 401" && "$r2" == *" 200" ]]; then
  ok "token cambiato nel .env: il vecchio dà 401, il nuovo funziona"
else
  fail "dopo il cambio del token: vecchio '$r', nuovo '$r2'"
fi

echo
if [[ "$FAILS" -eq 0 ]]; then echo "PASS"; else echo "FAIL ($FAILS)"; exit 1; fi

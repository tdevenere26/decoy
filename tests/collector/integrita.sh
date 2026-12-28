#!/usr/bin/env bash
# Prova della catena d'integrità degli eventi (RS6) nel docker-compose vero.
#  1. gli eventi raccolti hanno un'impronta e la verifica li trova integri;
#  2. l'ultima impronta viene scritta nel volume "anchors", che il database non monta;
#  3. la verifica scopre un evento modificato, uno tolto dal mezzo e la coda tagliata, anche se chi
#     li tocca è l'amministratore del database; rimesso tutto a posto, torna integra;
#  4. un container del collettore ricreato continua la stessa catena.
# La conservazione (RS15) insieme alla verifica è in IntegrityIntegrationTest.
# Progetto Compose separato (decoy-test-int): non tocca il laboratorio.
# Uso: bash tests/collector/integrita.sh   (SKIP_BUILD=1 se le immagini sono già costruite)
set -euo pipefail
cd "$(dirname "$0")/../.."
export COMPOSE_PROJECT_NAME=decoy-test-int
DC="docker compose --env-file .env.example"
LOGS=collector/src/test/resources/log-reali
TOKEN=$(sed -n 's/^COLLECTOR_TOKEN_SSH=//p' .env.example)
ok()   { echo "[OK]   $*"; }
fail() { echo "[FAIL] $*"; $DC logs --tail=20 collector; exit 1; }
cleanup() { [[ "${KEEP:-0}" == 1 ]] || $DC --profile tools down -v >/dev/null 2>&1 || true; }
trap cleanup EXIT

[[ "${SKIP_BUILD:-0}" == 1 ]] || $DC --profile tools build -q collector events-db attacker
$DC up -d collector events-db >/dev/null

mgmt() {
  docker run --rm -i --network "${COMPOSE_PROJECT_NAME}_mgmt-net" --cap-drop ALL \
    --security-opt no-new-privileges:true decoy/attacker "$@"
}
sql() { $DC exec -T events-db psql -U collector -d decoy_events -v ON_ERROR_STOP=1 -qtAc "$1"; }
wait_ready() {
  for _ in $(seq 1 60); do
    [[ "$(mgmt curl -s --max-time 2 http://collector:8080/health 2>/dev/null || true)" == ok ]] && return 0
    sleep 2
  done
  fail "il collettore non è partito"
}
# verify CODICE TESTO DESCRIZIONE: il comando "verifica" esce con CODICE e scrive TESTO
verify() {
  local out rc=0
  out=$($DC run --rm -T --no-deps collector verifica 2>/dev/null) || rc=$?
  [[ "$rc" == "$1" && "$out" == *"$2"* ]] && ok "$3" || fail "$3: codice $rc, $out"
}
anchored() { $DC exec -T collector sh -c 'cat /anchors/anchors.jsonl 2>/dev/null' | grep -c "\"seq\":$1," || true; }

wait_ready
python3 -c 'import json,sys; print(json.dumps([{"log": l.rstrip("\n")} for l in open(sys.argv[1], encoding="utf-8")]))' "$LOGS/ssh-events.jsonl" \
  | mgmt curl -s -o /dev/null -X POST -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
      --data-binary @- http://collector:8080/ingest
n=$(sql "SELECT count(*) FROM events WHERE hash IS NOT NULL AND prev_hash IS NOT NULL")
[[ "$n" == 7 ]] && ok "7 eventi veri salvati, tutti con impronta" || fail "eventi con impronta: $n"
last=$(sql "SELECT max(seq) FROM events")
for _ in $(seq 1 60); do [[ "$(anchored "$last")" -ge 1 ]] && break; sleep 1; done
[[ "$(anchored "$last")" -ge 1 ]] && ok "ultima impronta scritta nel volume delle ancore" || fail "nessuna ancora per l'evento $last"
mounts=$(docker inspect -f '{{range .Mounts}}{{.Name}} {{end}}' "$($DC ps -q events-db)")
[[ "$mounts" != *anchors* ]] && ok "il database eventi non vede le ancore" || fail "events-db monta $mounts"
verify 0 "CATENA INTEGRA" "verifica: catena integra"

mid=$(sql "SELECT seq FROM events ORDER BY seq OFFSET 3 LIMIT 1")
sql "CREATE TABLE copia AS SELECT * FROM events"
sql "UPDATE events SET source_ip = '10.0.0.1' WHERE seq = $mid"
verify 1 "evento $mid: il contenuto non corrisponde" "scoperto un evento modificato"
sql "UPDATE events e SET source_ip = c.source_ip FROM copia c WHERE c.seq = e.seq AND e.seq = $mid"
sql "DELETE FROM events WHERE seq = $mid"
verify 1 "prima di lui mancano eventi" "scoperto un evento tolto dal mezzo"
sql "INSERT INTO events SELECT * FROM copia WHERE seq = $mid"
verify 0 "CATENA INTEGRA" "rimesso l'evento: di nuovo integra"
sql "DELETE FROM events WHERE seq >= $last"
verify 1 "evento $last: manca, ma c'è la sua ancora" "scoperta la coda tagliata, grazie all'ancora"
sql "INSERT INTO events SELECT * FROM copia WHERE seq >= $last"

$DC up -d --force-recreate --no-deps collector >/dev/null
wait_ready
verify 0 "CATENA INTEGRA" "collettore ricreato: stessa catena e stesse ancore"
echo; echo "PASS"

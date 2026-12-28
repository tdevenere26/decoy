#!/usr/bin/env bash
# Prova di carico del collettore (RNF5): almeno 50 eventi al secondo senza blocco e senza perdite.
# Invia 6000 righe vere del pannello, tutte diverse, con 4 invii in parallelo, il più in fretta
# possibile: molto oltre la soglia per sorgente. Quando il collettore risponde 429 il client aspetta
# e riprova, come fa Fluent Bit.
#  1. sono salvate tutte e 6000, una volta sola; 2. il ritmo è almeno 50 al secondo;
#  3. oltre la soglia arriva davvero il 429; 4. alla fine il collettore risponde ancora;
#  5. con Fluent Bit vero: 8000 righe scritte in due blocchi nel log del pannello arrivano tutte,
#     anche se il secondo trova la soglia superata (Fluent Bit riprova dopo un 429 e non scarta niente).
# Progetto Compose separato (decoy-test-car): non tocca il laboratorio.
# Uso: bash tests/collector/carico.sh   (SKIP_BUILD=1 se le immagini sono già costruite)
set -euo pipefail
cd "$(dirname "$0")/../.."
export COMPOSE_PROJECT_NAME=decoy-test-car
DC="docker compose --env-file .env.example"
TOKEN=$(sed -n 's/^COLLECTOR_TOKEN_WEB=//p' .env.example)
LINES=6000
BATCH=100
ok()   { echo "[OK]   $*"; }
fail() { echo "[FAIL] $*"; $DC logs --tail=20 collector; exit 1; }
WORK=$(mktemp -d)
cleanup() {
  rm -rf "$WORK"
  [[ "${KEEP:-0}" == 1 ]] || $DC --profile tools down -v >/dev/null 2>&1 || true
}
trap cleanup EXIT

[[ "${SKIP_BUILD:-0}" == 1 ]] || $DC --profile tools build -q collector events-db log-shipper attacker
$DC up -d collector events-db >/dev/null
mgmt() {
  docker run --rm -i --network "${COMPOSE_PROJECT_NAME}_mgmt-net" --cap-drop ALL \
    --security-opt no-new-privileges:true decoy/attacker "$@"
}
sql() { $DC exec -T events-db psql -U collector -d decoy_events -tAc "$1"; }
ready=""
for _ in $(seq 1 60); do
  ready=$(mgmt curl -s --max-time 2 http://collector:8080/health 2>/dev/null || true)
  [[ "$ready" == ok ]] && break
  sleep 2
done
[[ "$ready" == ok ]] || fail "il collettore non è partito"

# I corpi delle richieste, preparati prima: il tempo misurato è solo quello del collettore
python3 - "$WORK" "$LINES" "$BATCH" <<'PY'
import json, sys, datetime
work, lines, batch = sys.argv[1], int(sys.argv[2]), int(sys.argv[3])
start = datetime.datetime(2026, 12, 1, tzinfo=datetime.timezone.utc)
for b in range(lines // batch):
    rows = []
    for i in range(batch):
        ts = (start + datetime.timedelta(milliseconds=b * batch + i)).isoformat(timespec="milliseconds").replace("+00:00", "Z")
        rows.append({"log": json.dumps({"ts": ts, "trap": "web-panel", "type": "web.page.view",
                     "src_ip": "10.0.0.7", "user_agent": "carico", "details": {"path": "/home"}})})
    with open(f"{work}/{b:03}.json", "w") as f:
        json.dump(rows, f)
PY

begin=$(date +%s)
codes=$(tar -C "$WORK" -cf - . | mgmt bash -c '
  mkdir /tmp/c && tar -C /tmp/c -xf - 2>/dev/null
  send() {
    for _ in $(seq 1 240); do
      code=$(curl -s -o /dev/null -w "%{http_code}" -X POST -H "Authorization: Bearer $1" \
        -H "Content-Type: application/json" --data-binary "@$2" http://collector:8080/ingest)
      echo "$code"
      [[ "$code" == 200 ]] && return
      sleep 0.5
    done
  }
  export -f send
  ls /tmp/c/*.json | xargs -P 4 -I{} bash -c "send \"\$1\" \"\$2\"" _ '"$TOKEN"' {}')
secs=$(( $(date +%s) - begin )); [[ "$secs" -ge 1 ]] || secs=1

n=$(sql "SELECT count(*) FROM events")
[[ "$n" == "$LINES" ]] && ok "salvati $n eventi su $LINES, nessuno perso né doppio" || fail "salvati $n eventi su $LINES"
[[ $((LINES / secs)) -ge 50 ]] && ok "$LINES eventi in $secs s: $((LINES / secs)) al secondo (minimo richiesto 50)" \
  || fail "solo $((LINES / secs)) eventi al secondo"
slow=$(grep -c '^429$' <<<"$codes" || true)
[[ "$slow" -ge 1 ]] && ok "oltre la soglia: $slow risposte 429, righe riprese al tentativo dopo" || fail "la soglia non è mai scattata"
other=$(grep -v -c -E '^(200|429)$' <<<"$codes" || true)
[[ "$other" == 0 ]] && ok "nessun'altra risposta" || fail "$other risposte diverse da 200 e 429"
[[ "$(mgmt curl -s --max-time 5 http://collector:8080/health)" == ok ]] && ok "dopo il carico il collettore risponde" || fail "il collettore non risponde più"

# Fluent Bit vero, con la configurazione del laboratorio
FB=8000
$DC up -d --no-deps log-shipper >/dev/null
python3 - "$FB" <<'PY' | docker run --rm -i -v "${COMPOSE_PROJECT_NAME}_web-logs:/w" decoy/attacker \
  bash -c 'cat > /tmp/nuove && touch /w/events.jsonl && chmod 644 /w/events.jsonl
    head -n 5000 /tmp/nuove >> /w/events.jsonl; sleep 5; tail -n +5001 /tmp/nuove >> /w/events.jsonl'
import datetime, json, sys
start = datetime.datetime(2026, 12, 2, tzinfo=datetime.timezone.utc)
for i in range(int(sys.argv[1])):
    ts = (start + datetime.timedelta(milliseconds=i)).isoformat(timespec="milliseconds").replace("+00:00", "Z")
    print(json.dumps({"ts": ts, "trap": "web-panel", "type": "web.page.view", "src_ip": "10.0.0.8",
                      "user_agent": "carico", "details": {"path": "/home"}}))
PY
for _ in $(seq 1 90); do
  n=$(sql "SELECT count(*) FROM events WHERE source_ip = '10.0.0.8'")
  [[ "$n" -ge "$FB" ]] && break
  sleep 1
done
[[ "$n" == "$FB" ]] && ok "Fluent Bit: arrivate tutte le $FB righe scritte in due blocchi" || fail "Fluent Bit: arrivate $n righe su $FB"
slow=$($DC logs log-shipper 2>&1 | grep -c 'HTTP status=429' || true)
[[ "$slow" -ge 1 ]] && ok "Fluent Bit ha ricevuto $slow volte il 429 e ha riprovato" || fail "la soglia non è scattata con Fluent Bit"
echo; echo "PASS"

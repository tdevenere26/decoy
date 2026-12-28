#!/usr/bin/env bash
# Prova end-to-end delle catene (RF13-RF15, RF18, RF20, RF21). In un ambiente effimero, per ogni
# catena di scenarios/:
#   1. la esegue con l'orchestratore, da un indirizzo IP solo suo;
#   2. aspetta che i suoi eventi siano arrivati al collettore e che la correlazione li abbia
#      esaminati tutti;
#   3. confronta gli allarmi attesi (expected nello YAML) con quelli rilevati;
#   4. riporta le esche allo stato iniziale (scripts/reset-esche.sh).
# Misura CPU e RAM durante l'esecuzione e alla fine cancella tutto.
# Esce con 0 solo se TUTTE le catene terminano E gli allarmi sono esattamente quelli attesi.
#
# Gira in un progetto Compose SEPARATO ("decoy-chains", con volumi, reti e sottoreti propri): non
# tocca né l'ambiente di laboratorio né le altre prove.
# Usa .env.example, perché le credenziali scritte nelle catene sono quelle.
#
# Uso:  bash tests/e2e/chains.sh [CATENA...]    (SKIP_BUILD=1 per non ricostruire le immagini)
#       bash tests/e2e/chains.sh A-web benigna  solo quelle due; senza nomi, tutte
#       bash tests/e2e/chains.sh D-pivot D-pivot D-pivot   la stessa tre volte di fila (RNF8)
#       bash tests/e2e/chains.sh A-web@1 A-web@2  due varianti: ordine, pause e client diversi (RF29)
#       OUT=cartella per non sovrascrivere i report di un'esecuzione precedente
# Output in target/e2e/: CATENA.json (il report), CATENA.log (messaggi del confronto),
#       stats.csv e summary.md. Il summary elenca le catene di QUESTA esecuzione.
set -euo pipefail
# numeri con il punto decimale anche sul Mac in italiano (altrimenti awk scrive e legge "24,0")
export LC_ALL=C
cd "$(dirname "$0")/../.."

OUT=${OUT:-target/e2e}
mkdir -p "$OUT"

# Tutte le variabili di .env.example, qualunque siano, esportate: le vede anche
# scripts/reset-esche.sh, che altrimenti userebbe il file .env di chi lancia la prova. Si leggono
# come testo, senza farle interpretare alla shell; il \r c'è se Git ha convertito i fine riga (WSL).
while IFS= read -r line || [[ -n "$line" ]]; do
  line="${line%$'\r'}"
  if [[ "$line" =~ ^[A-Za-z_][A-Za-z0-9_]*= ]]; then export "${line?}"; fi
done < .env.example

export COMPOSE_PROJECT_NAME=decoy-chains
export COMPOSE_FILE=docker-compose.yml:tests/e2e/compose.chains.yaml COMPOSE_PATH_SEPARATOR=:
# Sottorete diversa dal laboratorio e dalle altre prove (elenco nel README): possono girare insieme.
export SSH_BACKEND_SUBNET=10.89.2.0/29 SSH_TRAP_BACKEND_IP=10.89.2.2
export RUNNER_IP=10.89.32.10
dc() { docker compose --profile tools "$@"; }

# Tempi della raccolta. SETTLE è decoy.correlation.settle del collettore (application.properties):
# un evento viene esaminato solo 10 secondi dopo la sua ora.
SETTLE=10
QUIET=5            # secondi di fila senza novità prima di considerare finita la raccolta
COLLECT_MAX=120    # oltre, la raccolta è incompleta e la catena è rossa

sampler_pid=""
# shellcheck disable=SC2329  # la chiama "trap ... EXIT" qui sotto
cleanup() {
  [[ -n "$sampler_pid" ]] && kill "$sampler_pid" 2>/dev/null || true
  dc down -v --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

# --- attese di avvio -----------------------------------------------------------------------------

# wait_until SERVIZIO SECONDI COMANDO...: ripete il comando finché riesce.
wait_until() {
  local service="$1" seconds="$2" i
  shift 2
  for ((i = 0; i < seconds; i++)); do
    if "$@" >/dev/null 2>&1; then return 0; fi
    sleep 1
  done
  echo "ERRORE: $service non è pronto dopo ${seconds}s" >&2
  dc logs --tail=50 "$service" >&2 || true
  return 1
}

# Nei log del container attuale c'è la riga che dice "sono pronto"? (niente "dc logs | grep -q":
# grep chiude la pipe appena trova la riga e, con pipefail, il comando risulterebbe fallito)
log_has() { local text; text=$(dc logs "$1" 2>&1); [[ "$text" == *"$2"* ]]; }

# Le esche si interrogano da dentro il loro container: nessun evento con l'indirizzo di un runner.
wait_traps() {
  wait_until ssh-trap 60 log_has ssh-trap "Server listening"
  # per rete e non per socket: durante la preparazione PostgreSQL risponde solo sul socket
  wait_until db-trap 90 dc exec -T db-trap pg_isready -q -h 127.0.0.1
  wait_until web-panel 120 log_has web-panel "Started WebPanelApplication"
  wait_until git-trap 120 log_has git-trap "esca Git pronta"
  wait_until git-trap 60 dc exec -T git-trap curl -fs http://127.0.0.1:3000/api/healthz
  # la pipeline parte da sola a ogni ricreazione dell'esca (RF19): il log archiviato dice che è finita
  wait_until git-trap 60 dc exec -T git-trap sh -c 'ls /var/lib/gitea/actions_log/infra/deploy-pipeline/*/*.log.zst'
}

# --- database eventi -----------------------------------------------------------------------------

events_sql() { dc exec -T events-db psql -U collector -d decoy_events -v ON_ERROR_STOP=1 -tAc "$1"; }

# Aspetta che la raccolta degli eventi successivi a START sia finita: almeno un evento dal runner,
# nessuno ancora da esaminare e nessuno nuovo per QUIET secondi, dopo che è passato SETTLE dalla
# fine della catena. Riempie "from_runner"; restituisce 1 se il tempo massimo non basta.
from_runner=0
wait_events() {
  local ip="$1" start="$2" ended now counts previous="" quiet=0 pending
  ended=$(date +%s)
  while true; do
    now=$(date +%s)
    counts=$(events_sql "SELECT count(*) FILTER (WHERE source_ip = '$ip') || ' ' || count(*) FILTER (WHERE NOT correlated)
      || ' ' || count(*) FROM events WHERE timestamp_ >= '$start'")
    read -r from_runner pending _ <<<"$counts"
    if [[ "$counts" == "$previous" && "$pending" == 0 && "$from_runner" -gt 0 ]]; then
      quiet=$((quiet + 1))
    else
      quiet=0
    fi
    previous="$counts"
    if [[ "$quiet" -ge "$QUIET" && $((now - ended)) -ge "$SETTLE" ]]; then return 0; fi
    if [[ $((now - ended)) -ge "$COLLECT_MAX" ]]; then return 1; fi
    sleep 1
  done
}

# Gli allarmi con almeno un evento successivo a START, di qualunque indirizzo, con i loro eventi.
alarms_json() {
  events_sql "SELECT coalesce(json_agg(json_build_object(
      'alarm_id', a.alarm_id, 'attacker_ip', a.attacker_ip, 'opened_by', a.opened_by,
      'first_event_at', a.first_event_at, 'last_event_at', a.last_event_at,
      'eventi', (SELECT coalesce(json_agg(json_build_object(
          'event_id', e.event_id, 'timestamp', e.timestamp_, 'trap_type', e.trap_type,
          'event_type', e.event_type, 'source_ip', e.source_ip, 'mitre_technique', e.mitre_technique,
          'fingerprint', e.fingerprint)
          ORDER BY e.timestamp_), '[]') FROM events e WHERE e.alarm_id = a.alarm_id)
    ) ORDER BY a.created_at), '[]')
    FROM alarms a WHERE EXISTS (SELECT 1 FROM events e WHERE e.alarm_id = a.alarm_id AND e.timestamp_ >= '$1')"
}

# --- una catena ----------------------------------------------------------------------------------

# run_chain NOME NUMERO_VARIANTE FILE_REPORT (0 = catena com'è scritta): esegue, raccoglie, confronta. Restituisce il codice del confronto (0 = coincide).
# Si chiama dentro un "if", dove bash ignora "set -e": ogni passo indispensabile ha il suo "|| return".
run_chain() {
  local name="$1" number="$2" report="$3" start run_json alarms complete=true variant=()
  [[ "$number" == 0 ]] || variant=(--variant "$number")
  # l'ora la dice il database, arrotondata al secondo: i log di Gitea non hanno i decimali
  start=$(events_sql "SELECT date_trunc('second', now())") || return 4
  # stdout è il JSON dell'esecuzione, i log vanno su stderr; il fallimento lo giudica il confronto
  run_json=$(dc run --rm -T orchestrator run "/scenarios/$name.yaml" ${variant[@]+"${variant[@]}"}) || true
  wait_events "$RUNNER_IP" "$start" || complete=false
  alarms=$(alarms_json "$start") || return 4
  # Il confronto non deve parlare con nessuno: niente rete.
  printf '{"run":%s,"ip":"%s","raccolta_completa":%s,"eventi_dal_runner":%s,"allarmi":%s}' \
      "${run_json:-null}" "$RUNNER_IP" "$complete" "$from_runner" "$alarms" \
    | docker run --rm -i --network none --read-only --cap-drop ALL decoy/orchestrator \
        compare "/scenarios/$name.yaml" > "$OUT/$report.json" 2> "$OUT/$report.log"
}

# --- prova ---------------------------------------------------------------------------------------

chains=()
if [[ $# -gt 0 ]]; then
  for name in "$@"; do
    [[ "$name" =~ ^[^@]+(@[1-9][0-9]{0,3})?$ && -f "scenarios/${name%@*}.yaml" ]] \
      || { echo "ERRORE: scenarios/${name%@*}.yaml non esiste o numero di variante sbagliato" >&2; exit 2; }
    chains+=("$name")
  done
else
  for file in scenarios/*.yaml; do chains+=("$(basename "$file" .yaml)"); done
fi

SERVICES=(ssh-trap ssh-proxy db-trap web-panel git-trap events-db collector log-shipper)
if [[ "${SKIP_BUILD:-0}" != "1" ]]; then
  dc build "${SERVICES[@]}" orchestrator
fi

started=$(date +%s)
dc up -d "${SERVICES[@]}"
wait_until collector 120 dc exec -T collector curl -fs http://127.0.0.1:8080/health
wait_until ssh-proxy 60 log_has ssh-proxy "ssh-proxy in ascolto"
wait_traps
ready=$(( $(date +%s) - started ))
echo "ambiente pronto in $ready s"
# RNF2: con le immagini già costruite l'ambiente deve partire in meno di 60 secondi
[[ "$ready" -lt 60 ]] || echo "ATTENZIONE (RNF2): avvio in $ready s, obiettivo meno di 60"

bash tests/e2e/sample-stats.sh "$COMPOSE_PROJECT_NAME" "$OUT/stats.csv" 2 &
sampler_pid=$!

failed=0
results=()
n=0
for name in "${chains[@]}"; do
  n=$((n + 1))
  export RUNNER_IP="10.89.32.$((10 + n))"
  chain="${name%@*}"; number=0
  if [[ "$name" == *@* ]]; then number="${name#*@}"; fi
  report="${name/@/-variante-}"
  # la stessa catena più volte: un report per esecuzione
  if [[ -e "$OUT/$report.log" && " ${done_names:-} " == *" $name "* ]]; then report="$report-$n"; fi
  done_names="${done_names:-} $name"
  echo "=== $name (da $RUNNER_IP)"
  : > "$OUT/$report.log"
  if run_chain "$chain" "$number" "$report"; then
    echo "$name OK"
    results+=("| $name | $RUNNER_IP | OK | |")
  else
    code=$?
    cat "$OUT/$report.log" >&2
    echo "$name FALLITA (codice $code)"
    problems=$(sed -n 's/^  - //p' "$OUT/$report.log" | tr '|' '/' | paste -s -d ';' -)
    results+=("| $name | $RUNNER_IP | **FALLITA** (codice $code) | $problems |")
    failed=1
  fi
  # RS12-RS14: la catena dopo trova esche nuove, non i resti di questa
  bash scripts/reset-esche.sh
  wait_traps
done

kill "$sampler_pid" 2>/dev/null || true
wait "$sampler_pid" 2>/dev/null || true   # niente messaggio "Terminated" nel log
sampler_pid=""

{
  echo "Avvio dell'ambiente: $ready s (RNF2: obiettivo meno di 60)"
  echo
  echo "## Catene"
  echo "| catena | indirizzo | esito | problemi |"
  echo "|---|---|---|---|"
  printf '%s\n' "${results[@]}"
  echo
  echo "## Picco di risorse durante le catene"
  echo "| container | CPU max (%) | RAM max (MiB) |"
  echo "|---|---|---|"
  awk -F, 'NR > 1 {
      if ($3 > cpu[$2]) cpu[$2] = $3
      if ($4 > mem[$2]) mem[$2] = $4
    } END { for (c in cpu) printf "| %s | %.1f | %.1f |\n", c, cpu[c], mem[c] }' "$OUT/stats.csv" | sort
} > "$OUT/summary.md"
cat "$OUT/summary.md"

# Su GitHub Actions il riepilogo compare anche nella pagina dell'esecuzione.
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then cat "$OUT/summary.md" >> "$GITHUB_STEP_SUMMARY"; fi

exit "$failed"

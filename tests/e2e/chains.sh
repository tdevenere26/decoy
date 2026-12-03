#!/usr/bin/env bash
# Prova end-to-end delle catene (RF13, RF14): avvia un ambiente effimero, esegue ogni catena in
# scenarios/ con l'orchestratore, misura CPU/RAM durante l'esecuzione e alla fine cancella tutto.
# Esce con 0 solo se TUTTE le catene terminano con successo: è questo che rende rossa la CI.
#
# Le catene percorrono fino a due esche: la catena SSH (esempio.yaml) usa ssh-trap e ssh-proxy;
# la catena web→db (web-db.yaml) usa web-panel e db-trap. Si avviano tutte e quattro le esche.
#
# Gira in un progetto Compose SEPARATO ("decoy-chains", con volumi, reti e sottorete propri): non
# tocca né l'ambiente di laboratorio né le prove di Teodora (progetto "decoy-e2e").
# Usa .env.example, perché le credenziali scritte nelle catene sono quelle.
#
# Uso:  bash tests/e2e/chains.sh            (SKIP_BUILD=1 per non ricostruire le immagini)
# Output: target/e2e/stats.csv e target/e2e/summary.md
set -euo pipefail
# numeri con il punto decimale anche sul Mac in italiano (altrimenti awk scrive e legge "24,0")
export LC_ALL=C
cd "$(dirname "$0")/../.."

PROJECT=decoy-chains
OUT=target/e2e
mkdir -p "$OUT"

# Sottorete diversa dal laboratorio (10.89.0.0/29) e dalle prove di Teodora (10.89.1.0/29):
# i tre ambienti possono girare insieme.
export SSH_BACKEND_SUBNET=10.89.2.0/29 SSH_TRAP_BACKEND_IP=10.89.2.2
dc() { docker compose -p "$PROJECT" --env-file .env.example --profile tools "$@"; }

sampler_pid=""
# shellcheck disable=SC2329  # la chiama "trap ... EXIT" qui sotto
cleanup() {
  [[ -n "$sampler_pid" ]] && kill "$sampler_pid" 2>/dev/null || true
  dc down -v --remove-orphans >/dev/null 2>&1 || true
}
trap cleanup EXIT

# Aspetta che nei log del servizio compaia la riga che dice "sono pronto".
wait_for_log() {
  local service="$1" text="$2" seconds="$3"
  for ((i = 0; i < seconds; i++)); do
    if dc logs "$service" 2>&1 | grep -q "$text"; then return 0; fi
    sleep 1
  done
  echo "ERRORE: $service non è pronto dopo ${seconds}s (attesa la riga «$text»)" >&2
  dc logs "$service" >&2 || true
  return 1
}

# db-trap scrive i log su un file (non su "docker logs"), quindi la prontezza si chiede a
# PostgreSQL con pg_isready, dal di dentro del container.
wait_for_pg() {
  local service="$1" seconds="$2"
  for ((i = 0; i < seconds; i++)); do
    if dc exec -T "$service" pg_isready -q >/dev/null 2>&1; then return 0; fi
    sleep 1
  done
  echo "ERRORE: $service (PostgreSQL) non è pronto dopo ${seconds}s" >&2
  dc logs "$service" >&2 || true
  return 1
}

if [[ "${SKIP_BUILD:-0}" != "1" ]]; then
  dc build ssh-trap ssh-proxy db-trap web-panel orchestrator
fi

started=$(date +%s)
dc up -d ssh-trap ssh-proxy db-trap web-panel
wait_for_log ssh-trap "Server listening" 60
wait_for_log ssh-proxy "ssh-proxy in ascolto" 60
wait_for_pg db-trap 60
wait_for_log web-panel "Started WebPanelApplication" 120
echo "ambiente pronto in $(( $(date +%s) - started )) s"

bash tests/e2e/sample-stats.sh "$PROJECT" "$OUT/stats.csv" 2 &
sampler_pid=$!

failed=0
results=()
for chain in scenarios/*.yaml; do
  name=$(basename "$chain")
  echo "=== $name"
  if dc run --rm orchestrator run "/scenarios/$name"; then
    echo "$name OK"
    results+=("| $name | OK |")
  else
    code=$?
    echo "$name FALLITA (codice $code)"
    results+=("| $name | **FALLITA** (codice $code) |")
    failed=1
  fi
done

sleep 2                      # almeno un campione dopo l'ultima catena
kill "$sampler_pid" 2>/dev/null || true
wait "$sampler_pid" 2>/dev/null || true   # niente messaggio "Terminated" nel log
sampler_pid=""

{
  echo "## Catene"
  echo "| catena | esito |"
  echo "|---|---|"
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

#!/usr/bin/env bash
# Avvia tutto il laboratorio, dashboard compresa, dopo aver controllato che il computer lo confini.
#
# Uso (dalla cartella del repository):  bash scripts/avvia.sh
#
#   - Docker Engine 28 o successivo: serve alle reti "isolated" (RS1, RS7);
#   - il root di un'esca non deve essere root anche sul computer (RS12). Con Docker Desktop i
#     container stanno in una macchina virtuale; su Linux serve userns-remap (o Docker rootless), e
#     senza questo script non avvia niente;
#   - il .env: se manca lo crea scripts/genera-env.sh, con valori casuali.
set -euo pipefail
cd "$(dirname "$0")/.."

info=$(docker info --format '{{.ServerVersion}}|{{.OperatingSystem}}|{{range .SecurityOptions}}{{.}} {{end}}') \
  || { echo "Docker non risponde: avvialo e riprova." >&2; exit 1; }
IFS='|' read -r version os security <<<"$info"
(( ${version%%.*} >= 28 )) || { echo "Serve Docker Engine 28 o successivo, qui c'è $version." >&2; exit 1; }
case "$os $security" in
  "Docker Desktop"*|*name=userns*|*name=rootless*) ;;
  *) cat >&2 <<'MSG'
Su questo computer il root di un container è anche root del sistema: non avvio le esche (RS12).
Aggiungi "userns-remap": "default" a /etc/docker/daemon.json, riavvia Docker e riprova.
Le immagini e i volumi già presenti non si vedranno più finché l'opzione è attiva.
MSG
     exit 1 ;;
esac

[[ -e .env ]] || bash scripts/genera-env.sh
source scripts/plugin.sh
plugin_tokens .env
files=(-f docker-compose.yml -f compose.dashboard.yml)
while IFS= read -r f; do files+=(-f "$f"); done < <(plugin_compose_files)
docker compose "${files[@]}" up -d --build
port=$(grep -E '^DASHBOARD_PORT=' .env | cut -d= -f2 || true)
echo "Laboratorio avviato. Dashboard: http://127.0.0.1:${port:-3000}"

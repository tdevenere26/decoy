#!/usr/bin/env bash
# Crea il .env con valori casuali: ogni installazione ha honeytoken propri, diversi da quelli
# pubblici di .env.example e da qualsiasi credenziale vera (RS8).
#
# Uso (dalla cartella del repository):  bash scripts/genera-env.sh [file, di norma .env]
#
# Restano uguali all'esempio, di proposito, gli utenti dell'esca SSH (DECOY_USERS): sono le password
# deboli da cui l'attaccante entra, e le catene in scenarios/ partono da lì.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=${1:-.env}
[[ -e "$OUT" ]] && { echo "$OUT esiste già: non lo tocco. Per rigenerarlo, prima rinominalo." >&2; exit 1; }

# Caratteri casuali tra quelli dati. openssl usa il generatore del sistema operativo.
random() { # quanti alfabeto
  local n=$1 set=$2 s=''
  while (( ${#s} < n )); do s+=$(openssl rand -base64 96 | LC_ALL=C tr -dc "$set"); done
  printf '%s' "${s:0:n}"
}
strong() { random 32 'A-Za-z0-9'; }
# Un honeytoken deve sembrare la password di un servizio, non una chiave: prefisso credibile e 12
# caratteri casuali (oltre 60 bit, non si indovina e non si ripete).
bait() { printf '%s-%s' "$1" "$(random 12 'A-HJ-NP-Za-km-z2-9')"; }

umask 077
tmp=$(mktemp "$OUT.XXXXXX")
trap 'rm -f "$tmp"' EXIT
while IFS= read -r line || [[ -n "$line" ]]; do
  case "$line" in
    HT01_DB_PASSWORD=*)     line="HT01_DB_PASSWORD=$(bait Bk)" ;;
    HT02_CI_DB_PASSWORD=*)  line="HT02_CI_DB_PASSWORD=$(bait Cd)" ;;
    HT03_SSH_DB_PASSWORD=*) line="HT03_SSH_DB_PASSWORD=$(bait Bkj)" ;;
    HT04_SSH_PASSWORD=*)    line="HT04_SSH_PASSWORD=$(bait Svc)" ;;
    GIT_DEPLOY_PASSWORD=*)  line="GIT_DEPLOY_PASSWORD=$(bait Git)" ;;
    DB_SUPERUSER_PASSWORD=*|PANEL_DB_PASSWORD=*|EVENTS_DB_PASSWORD=*|API_DB_PASSWORD=*|COLLECTOR_ADMIN_TOKEN=*|COLLECTOR_TOKEN_*=*)
      line="${line%%=*}=$(strong)" ;;
    DECOY_API_PASSWORD=*)   line="DECOY_API_PASSWORD=$(random 16 'A-Za-z0-9')" ;;
  esac
  printf '%s\n' "$line"
done < .env.example > "$tmp"
mv "$tmp" "$OUT"
trap - EXIT
echo "creato $OUT con valori casuali. Utente e password della dashboard sono in DECOY_API_USER e DECOY_API_PASSWORD."

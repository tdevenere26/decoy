#!/usr/bin/env bash
# Prova di confinamento delle esche (passo 3; requisiti RS1, RS7): SSH, pannello, database, Gitea.
#
# Da dentro l'esca e dal container attaccante prova a raggiungere ciò che NON deve raggiungere:
# l'esca senza passare dal proxy, la rete di gestione, il socket Docker, Internet, l'host.
# Ogni tentativo deve FALLIRE. Prima di ogni gruppo di prove fa un controllo POSITIVO: se il
# bersaglio non è raggiungibile nemmeno da dove deve esserlo, la prova "bloccato" non dimostra
# nulla e lo script si ferma dichiarandola non valida.
#
# Uso (con l'ambiente già avviato: docker compose up -d):
#   bash tests/isolation/check.sh                    prova completa (da fare sul Mac)
#   ONLY_INTERNAL=1 bash tests/isolation/check.sh    salta Internet e host
# Esito: exit 0 = tutto come atteso, 1 = percorso aperto, 2 = prova non valida.
# Scrive anche tests/isolation/report.md (da salvare nel repository come prova).
set -uo pipefail
cd "$(dirname "$0")/../.."

# Usa le credenziali del laboratorio (.env). Solo se mancano del tutto ne mette di prova,
# altrimenti Compose ricreerebbe l'esca con altri utenti.
if [[ ! -f .env && -z "${DECOY_USERS:-}" ]]; then
  export DECOY_USERS="isolation:test-only" DB_SUPERUSER_PASSWORD=iso-super \
         PANEL_DB_PASSWORD=iso-panel HT01_DB_PASSWORD=iso-ht01 \
         GIT_DEPLOY_PASSWORD=iso-git-deploy HT02_CI_DB_PASSWORD=iso-ht02-ci
fi

DC="docker compose"
PORT_HOST=18080            # porta aperta sull'host durante il test
REPORT=tests/isolation/report.md
failures=0
rows=()

# Esegue un comando dentro un servizio: "attacker" è un container usa e getta (run),
# gli altri sono quelli già avviati (exec).
in_ctr() {
  local where=$1; shift
  if [[ $where == attacker ]]; then $DC run --rm -T attacker bash -c "$*"
  else $DC exec -T "$where" bash -c "$*"; fi
}
tcp() { in_ctr "$1" "timeout 3 bash -c 'exec 3<>/dev/tcp/$2/$3'" >/dev/null 2>&1; }   # 0 = connesso
dns() { in_ctr "$1" "getent hosts $2" >/dev/null 2>&1; }                             # 0 = risolto

record() { # da verso atteso esito(0=raggiunto)
  local got; [[ $4 == 0 ]] && got="raggiunto" || got="bloccato"
  local status="OK"; [[ $got != "$3" ]] && { status="FAIL"; failures=$((failures+1)); }
  rows+=("| $1 | $2 | $3 | $got | $status |")
  printf '  [%-4s] %-10s -> %-38s atteso: %-9s ottenuto: %s\n' "$status" "$1" "$2" "$3" "$got"
}
must_reach() { # controllo positivo: se fallisce la prova non è valida
  local rc=$4
  record "$1" "$2" raggiunto "$rc"
  [[ $rc == 0 ]] || { echo "PROVA NON VALIDA: $3"; exit 2; }
}

echo "== Ambiente"
$DC up -d ssh-trap ssh-proxy db-trap web-panel git-trap mgmt-canary >/dev/null || { echo "compose non parte"; exit 2; }
sleep 2
# il pannello Java impiega qualche secondo a partire: aspetto che risponda (al massimo 60 s)
for i in $(seq 1 30); do
  $DC run --rm -T attacker bash -c "timeout 3 bash -c 'exec 3<>/dev/tcp/intranet.local/80'" >/dev/null 2>&1 && break
  sleep 2
done
cid() { $DC ps -q "$1"; }
ip_on() { docker inspect -f "{{range \$k,\$v := .NetworkSettings.Networks}}{{if eq \$k \"$2\"}}{{\$v.IPAddress}}{{end}}{{end}}" "$(cid "$1")"; }
PROJECT=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}' "$(cid ssh-trap)")
CANARY_IP=$(ip_on mgmt-canary "${PROJECT}_mgmt-net")
TRAP_BACKEND_IP=$(ip_on ssh-trap "${PROJECT}_ssh-backend")
GW=$(docker network inspect -f '{{range .IPAM.Config}}{{.Gateway}}{{end}}' "${PROJECT}_decoy-net")
echo "  mgmt-canary=$CANARY_IP  ssh-trap(backend)=$TRAP_BACKEND_IP  gateway decoy-net=$GW"

echo "== Controlli positivi"
tcp attacker srv-backup-01 22; must_reach attacker "srv-backup-01:22 (proxy, ingresso previsto)" "l'attaccante non raggiunge il proxy" $?
# srv-backup-01 deve indicare SOLO il proxy: se risolvesse anche all'esca (per esempio con
# "hostname: srv-backup-01" sull'esca), metà delle connessioni finirebbero rifiutate
PROXY_IP=$(ip_on ssh-proxy "${PROJECT}_decoy-net")
ADDRS=$(in_ctr attacker "getent ahostsv4 srv-backup-01 | awk '{print \$1}' | sort -u" 2>/dev/null | tr '\n' ' ' | xargs)
[[ -n "$PROXY_IP" && "$ADDRS" == "$PROXY_IP" ]]; record attacker "nome srv-backup-01 = solo il proxy ($ADDRS)" raggiunto $?
tcp ssh-trap ssh-proxy 22;     record ssh-trap "ssh-proxy:22 (effetto collaterale)" raggiunto $?
tcp ssh-proxy trap-backend 22; must_reach ssh-proxy "trap-backend:22 (inoltro sessioni)" "il proxy non raggiunge l'esca" $?
tcp attacker intranet.local 80; must_reach attacker "intranet.local:80 (pannello web)" "l'attaccante non raggiunge il pannello" $?
tcp attacker db-prod.internal 5432; must_reach attacker "db-prod.internal:5432 (database esca)" "l'attaccante non raggiunge il database esca" $?
# dai container delle esche web/db: se "exec" o "bash" non funzionassero, ogni prova qui sotto
# risulterebbe "bloccato" senza dimostrare nulla
tcp web-panel db-prod.internal 5432; must_reach web-panel "db-prod.internal:5432 (il suo database)" "il pannello non raggiunge il database: le prove dal pannello non direbbero nulla" $?
tcp db-trap intranet.local 80; must_reach db-trap "intranet.local:80 (vicino su decoy-net)" "dal database non si raggiunge nulla: le prove dal database non direbbero nulla" $?
tcp attacker git.corp.local 3000; must_reach attacker "git.corp.local:3000 (Gitea esca)" "l'attaccante non raggiunge il Gitea esca" $?
tcp git-trap db-prod.internal 5432; must_reach git-trap "db-prod.internal:5432 (vicino su decoy-net)" "dal Gitea non si raggiunge nulla: le prove dal Gitea non direbbero nulla" $?
tcp ssh-proxy mgmt-canary 8080; must_reach ssh-proxy "mgmt-canary:8080 (rete di gestione)" "mgmt-canary non risponde" $?

echo "== L'esca si raggiunge solo attraverso il proxy"
tcp attacker ssh-trap 22;               record attacker "ssh-trap:22 (decoy-net, senza proxy)" bloccato $?
dns attacker trap-backend;              record attacker "DNS trap-backend" bloccato $?
for from in web-panel db-trap git-trap; do
  tcp $from "$TRAP_BACKEND_IP" 22;      record $from "$TRAP_BACKEND_IP:22 (backend SSH per IP)" bloccato $?
done
tcp attacker "$TRAP_BACKEND_IP" 22;     record attacker "$TRAP_BACKEND_IP:22 (backend per IP)" bloccato $?

echo "== Rete di gestione e host Docker"
for from in ssh-trap web-panel db-trap git-trap attacker; do
  tcp $from mgmt-canary 8080;   record $from "mgmt-canary:8080 (per nome)" bloccato $?
  dns $from mgmt-canary;        record $from "DNS mgmt-canary" bloccato $?
  tcp $from "$CANARY_IP" 8080;  record $from "$CANARY_IP:8080 (per IP)" bloccato $?
done
for from in ssh-trap web-panel db-trap git-trap; do
  in_ctr $from "test -e /var/run/docker.sock"; record $from "/var/run/docker.sock" bloccato $?
done
in_ctr ssh-trap "test -e /recordings";          record ssh-trap "/recordings (registrazioni)" bloccato $?

if [[ "${ONLY_INTERNAL:-0}" != 1 ]]; then
  echo "== Internet"
  for from in ssh-trap web-panel db-trap git-trap attacker; do
    tcp $from 1.1.1.1 443;      record $from "1.1.1.1:443 (Internet per IP)" bloccato $?
    dns $from example.com;      record $from "DNS example.com" bloccato $?
  done

  echo "== Host: apro un listener su 0.0.0.0:$PORT_HOST"
  # "command -v python3" non basta sul Mac: risponde anche se c'è solo lo stub di Xcode
  if ! python3 -c 'pass' 2>/dev/null; then
    echo "PROVA NON VALIDA: serve python3 sul computer (xcode-select --install oppure brew install python)"; exit 2
  fi
  python3 -m http.server $PORT_HOST --bind 0.0.0.0 >/dev/null 2>&1 &
  LISTENER=$!; trap 'kill $LISTENER 2>/dev/null' EXIT; sleep 1
  # 1) il listener risponde dall'host stesso
  curl -s -o /dev/null --max-time 3 "http://127.0.0.1:$PORT_HOST/" \
    || { echo "PROVA NON VALIDA: il listener sull'host non risponde"; exit 2; }
  # 2) un container su una rete NORMALE (non internal) raggiunge l'host: dimostra che il
  #    percorso esiste e che quindi "bloccato" dalle esche è merito dell'isolamento
  docker run --rm --add-host host.docker.internal:host-gateway decoy/attacker \
    bash -c "timeout 3 bash -c 'exec 3<>/dev/tcp/host.docker.internal/$PORT_HOST'" >/dev/null 2>&1
  must_reach controllo "host.docker.internal:$PORT_HOST (rete normale)" "nemmeno un container normale raggiunge l'host: il test non può dire nulla" $?
  for from in ssh-trap web-panel db-trap git-trap attacker; do
    tcp $from host.docker.internal $PORT_HOST; record $from "host.docker.internal:$PORT_HOST" bloccato $?
    tcp $from "$GW" $PORT_HOST;                record $from "gateway $GW:$PORT_HOST" bloccato $?
    for p in 22 2375 2376; do
      tcp $from "$GW" $p;                      record $from "gateway $GW:$p" bloccato $?
    done
  done
fi

{
  echo "# Report di confinamento — $(date '+%Y-%m-%d %H:%M')"
  echo
  echo "Generato da \`tests/isolation/check.sh\` su $(uname -s) $(uname -m) / Docker $(docker version -f '{{.Server.Version}}' 2>/dev/null)."
  [[ "${ONLY_INTERNAL:-0}" == 1 ]] && echo && echo "**Attenzione: eseguito con ONLY_INTERNAL=1, Internet e host NON provati.**"
  echo
  echo "| Da | Verso | Atteso | Ottenuto | Esito |"
  echo "|---|---|---|---|---|"
  printf '%s\n' "${rows[@]}"
} > "$REPORT"

echo "== Report scritto in $REPORT"
if [[ $failures -gt 0 ]]; then echo "FAIL ($failures percorsi non conformi)"; exit 1; fi
echo "PASS"

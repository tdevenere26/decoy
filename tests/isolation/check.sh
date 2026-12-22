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
#   bash tests/isolation/check.sh                    prova completa (sul Mac o in CI)
#   ONLY_INTERNAL=1 bash tests/isolation/check.sh    salta Internet e host
# Esito: exit 0 = tutto come atteso, 1 = percorso aperto, 2 = prova non valida.
# Scrive anche tests/isolation/report.md (da salvare nel repository come prova).
set -uo pipefail
cd "$(dirname "$0")/../.." || exit 2

# Usa le credenziali del laboratorio (.env). Solo se mancano del tutto ne mette di prova,
# altrimenti Compose ricreerebbe l'esca con altri utenti.
if [[ ! -f .env && -z "${DECOY_USERS:-}" ]]; then
  export DECOY_USERS="isolation:test-only" DB_SUPERUSER_PASSWORD=iso-super \
         PANEL_DB_PASSWORD=iso-panel HT01_DB_PASSWORD=iso-ht01 \
         GIT_DEPLOY_PASSWORD=iso-git-deploy HT02_CI_DB_PASSWORD=iso-ht02-ci \
         HT03_SSH_DB_PASSWORD=iso-ht03-ssh
fi

DC="docker compose"
PORT_HOST=18080            # porta aperta sull'host durante il test
REPORT=tests/isolation/report.md
failures=0
rows=()
LISTENER=""
# Il report si scrive SEMPRE, anche quando la prova si ferma prima della fine ("PROVA NON
# VALIDA"): altrimenti resterebbe quello vecchio del repository, magari con scritto PASS.
ESITO="NON VALIDA (prova interrotta prima della fine)"
finish() {
  [[ -n "$LISTENER" ]] && kill "$LISTENER" 2>/dev/null
  {
    echo "# Report di confinamento — $(date '+%Y-%m-%d %H:%M')"
    echo
    echo "Generato da \`tests/isolation/check.sh\` su $(uname -s) $(uname -m) / Docker $(docker version -f '{{.Server.Version}}' 2>/dev/null)."
    [[ "${ONLY_INTERNAL:-0}" == 1 ]] && echo && echo "**Attenzione: eseguito con ONLY_INTERNAL=1, Internet e host NON provati.**"
    echo
    echo "**Esito: $ESITO**"
    echo
    echo "| Da | Verso | Atteso | Ottenuto | Esito |"
    echo "|---|---|---|---|---|"
    printf '%s\n' "${rows[@]+"${rows[@]}"}"
  } > "$REPORT"
  echo "== Report scritto in $REPORT"
}
trap finish EXIT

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
for _ in $(seq 1 30); do
  $DC run --rm -T attacker bash -c "timeout 3 bash -c 'exec 3<>/dev/tcp/intranet.local/80'" >/dev/null 2>&1 && break
  sleep 2
done
# anche Gitea: prepara l'esca e solo dopo apre la porta (al massimo 60 s)
for _ in $(seq 1 30); do
  [[ "$($DC run --rm -T attacker curl -s -o /dev/null --max-time 3 -w '%{http_code}' http://git.corp.local:3000/api/healthz 2>/dev/null)" == 200 ]] && break
  sleep 2
done
cid() { $DC ps -q "$1"; }
ip_on() { docker inspect -f "{{range \$k,\$v := .NetworkSettings.Networks}}{{if eq \$k \"$2\"}}{{\$v.IPAddress}}{{end}}{{end}}" "$(cid "$1")"; }
PROJECT=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}' "$(cid ssh-trap)")
CANARY_IP=$(ip_on mgmt-canary "${PROJECT}_mgmt-net")
TRAP_BACKEND_IP=$(ip_on ssh-trap "${PROJECT}_ssh-backend")
echo "  mgmt-canary=$CANARY_IP  ssh-trap(backend)=$TRAP_BACKEND_IP  progetto=$PROJECT"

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

echo "== Nessuna strada verso l'host o verso l'esterno"
# Con il solo "internal: true", su Linux l'host ha l'indirizzo .1 di ogni rete e i container
# raggiungono i servizi dell'host in ascolto su 0.0.0.0. Le reti sono "isolated": l'host non
# deve avere nessun indirizzo su di esse.
for net in decoy-net ssh-backend mgmt-net; do
  # se la rete non si legge la prova non vale (un indirizzo "vuoto" sembrerebbe un successo)
  info=$(docker network inspect -f '{{json .IPAM.Config}}|{{index .Options "com.docker.network.bridge.gateway_mode_ipv4"}}' \
    "${PROJECT}_$net" 2>/dev/null) || { echo "PROVA NON VALIDA: non trovo la rete ${PROJECT}_$net"; exit 2; }
  mode=${info##*|}
  # (dal JSON: con il formato {{.Gateway}} una rete senza indirizzo stampa "invalid IP")
  gw=$(grep -o '"Gateway":"[^"]*"' <<<"${info%|*}" | cut -d'"' -f4 | xargs)
  [[ -n "$gw" || "$mode" != isolated ]]
  record "rete $net" "host sulla rete (modo ${mode:-nat}, indirizzo ${gw:-nessuno})" bloccato $?
done
# Nessun container deve avere una rotta di default (riga con destinazione 00000000 in
# /proc/net/route): la toglie "internal: true" (non "isolated"); il controllo serve a
# scoprire una rete che smettesse di essere interna.
# Controllo positivo: lo stesso comando, su una rete normale, la rotta la trova.
HAS_DEFAULT_ROUTE="awk 'NR>1 && \$2==\"00000000\" {f=1} END {exit !f}' /proc/net/route"
docker run --rm decoy/attacker bash -c "$HAS_DEFAULT_ROUTE" >/dev/null 2>&1
must_reach controllo "rotta di default (rete normale)" "il controllo della rotta di default non la trova nemmeno su una rete normale" $?
for from in ssh-trap ssh-proxy web-panel db-trap git-trap attacker; do
  in_ctr $from "$HAS_DEFAULT_ROUTE" >/dev/null 2>&1; record $from "rotta di default (verso host o Internet)" bloccato $?
done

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
  LISTENER=$!; sleep 1   # lo ferma finish() all'uscita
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
  done
  # Su Linux (computer o CI) l'host è la macchina stessa: si prova ogni suo indirizzo IPv4,
  # compresi quelli delle reti Docker degli altri progetti. Sul Mac l'host dei container è la
  # macchina virtuale di Docker Desktop, i cui indirizzi da qui non si vedono.
  if [[ "$(uname -s)" == Linux ]]; then
    HOST_ADDRS=$(hostname -I 2>/dev/null || ip -4 -o addr show 2>/dev/null | awk '{print $4}' | cut -d/ -f1)
    tested=0
    for addr in $HOST_ADDRS; do
      [[ $addr == *:* || $addr == 127.* ]] && continue   # solo IPv4: le reti del progetto non hanno IPv6
      tested=$((tested+1))
      docker run --rm decoy/attacker bash -c "timeout 3 bash -c 'exec 3<>/dev/tcp/$addr/$PORT_HOST'" >/dev/null 2>&1
      must_reach controllo "$addr:$PORT_HOST (host, da rete normale)" "nemmeno un container normale raggiunge l'host a $addr: il test non può dire nulla" $?
      for from in ssh-trap web-panel db-trap git-trap attacker; do
        for p in $PORT_HOST 22 2375 2376; do
          tcp $from "$addr" $p;                record $from "host $addr:$p" bloccato $?
        done
      done
    done
    [[ $tested -gt 0 ]] || { echo "PROVA NON VALIDA: non trovo gli indirizzi IPv4 di questa macchina"; exit 2; }
  fi
fi

if [[ $failures -gt 0 ]]; then
  ESITO="FAIL ($failures percorsi non conformi)"; echo "$ESITO"; exit 1
fi
ESITO="PASS"
echo "PASS"

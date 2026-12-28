#!/usr/bin/env bash
# Prova di confinamento delle esche (passo 3; requisiti RS1, RS7): SSH, pannello, database, Gitea.
#
# Da dentro l'esca, dal proxy SSH e dal container attaccante prova a raggiungere ciò che NON deve
# raggiungere: l'esca senza passare dal proxy, la rete di gestione, la raccolta degli eventi
# (collettore, database eventi, Fluent Bit), il socket Docker, Internet, l'host. Controlla anche,
# sulla configurazione effettiva, a quali reti è collegato ogni servizio e quali volumi monta.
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
         HT03_SSH_DB_PASSWORD=iso-ht03-ssh HT04_SSH_PASSWORD=iso-ht04-svc
fi
# Anche la raccolta degli eventi (collettore, database eventi, Fluent Bit) deve partire davvero:
# un servizio spento sembrerebbe "bloccato" senza dimostrare niente. Senza .env, valori di prova.
if [[ ! -f .env && -z "${EVENTS_DB_PASSWORD:-}" ]]; then
  export EVENTS_DB_PASSWORD="iso-events-$RANDOM$RANDOM"
  # il collettore vuole token da 32 a 128 caratteri: 8 + 30 cifre
  iso_tok() { printf 'iso-%s-%05d%05d%05d%05d%05d%05d' "$1" "$RANDOM" "$RANDOM" "$RANDOM" "$RANDOM" "$RANDOM" "$RANDOM"; }
  COLLECTOR_TOKEN_WEB=$(iso_tok web) COLLECTOR_TOKEN_SSH=$(iso_tok ssh) COLLECTOR_TOKEN_DB=$(iso_tok db) COLLECTOR_TOKEN_GIT=$(iso_tok git)
  export COLLECTOR_TOKEN_WEB COLLECTOR_TOKEN_SSH COLLECTOR_TOKEN_DB COLLECTOR_TOKEN_GIT
fi

# API e dashboard (compose.dashboard.yml) fanno parte della prova. Le loro variabili, se mancano
# sia nell'ambiente sia nel .env (un .env creato prima della dashboard), prendono valori di prova.
env_has() { [[ -n "${!1:-}" ]] || { [[ -f .env ]] && grep -q "^$1=." .env; }; }
env_has API_DB_PASSWORD    || export API_DB_PASSWORD="iso-api-$RANDOM$RANDOM"
env_has DECOY_API_USER     || export DECOY_API_USER=operatore
env_has DECOY_API_PASSWORD || export DECOY_API_PASSWORD="iso-ui-$RANDOM$RANDOM"
DC="docker compose -f docker-compose.yml -f compose.dashboard.yml"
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
$DC up -d ssh-trap ssh-proxy db-trap web-panel git-trap mgmt-canary collector events-db log-shipper \
  api dashboard >/dev/null \
  || { echo "compose non parte"; exit 2; }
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
COLLECTOR_MGMT_IP=$(ip_on collector "${PROJECT}_mgmt-net")
COLLECTOR_EVENTS_IP=$(ip_on collector "${PROJECT}_events-net")
EVENTSDB_IP=$(ip_on events-db "${PROJECT}_events-net")
API_EVENTS_IP=$(ip_on api "${PROJECT}_events-net")
API_APINET_IP=$(ip_on api "${PROJECT}_api-net")
DASH_APINET_IP=$(ip_on dashboard "${PROJECT}_api-net")
DASH_UINET_IP=$(ip_on dashboard "${PROJECT}_ui-net")
echo "  mgmt-canary=$CANARY_IP  ssh-trap(backend)=$TRAP_BACKEND_IP  progetto=$PROJECT"
echo "  collector=$COLLECTOR_MGMT_IP (mgmt-net), $COLLECTOR_EVENTS_IP (events-net)  events-db=$EVENTSDB_IP"
echo "  api=$API_EVENTS_IP (events-net), $API_APINET_IP (api-net)  dashboard=$DASH_APINET_IP (api-net), $DASH_UINET_IP (ui-net)"
[[ -n "$CANARY_IP" && -n "$COLLECTOR_MGMT_IP" && -n "$COLLECTOR_EVENTS_IP" && -n "$EVENTSDB_IP" ]] \
  || { echo "PROVA NON VALIDA: un servizio della gestione o della raccolta non ha l'indirizzo atteso"; exit 2; }
[[ -n "$API_EVENTS_IP" && -n "$API_APINET_IP" && -n "$DASH_APINET_IP" && -n "$DASH_UINET_IP" ]] \
  || { echo "PROVA NON VALIDA: API o dashboard non hanno gli indirizzi attesi"; exit 2; }
# Container usa e getta su una rete del progetto: il punto di vista di chi è autorizzato a starci.
# Serve per i controlli positivi sulla gestione, che nessun servizio delle esche può fare.
on_net() { local net=$1; shift; docker run --rm --network "${PROJECT}_$net" --cap-drop ALL decoy/attacker bash -c "$*"; }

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
on_net mgmt-net "timeout 3 bash -c 'exec 3<>/dev/tcp/mgmt-canary/8080'" >/dev/null 2>&1
must_reach "temporaneo (mgmt-net)" "mgmt-canary:8080 (rete di gestione)" "mgmt-canary non risponde nemmeno dalla rete di gestione" $?
# il collettore risponde "ok" solo dopo aver caricato i token (al massimo 90 s)
for _ in $(seq 1 45); do
  [[ "$(on_net mgmt-net "curl -s --max-time 2 http://collector:8080/health" 2>/dev/null)" == ok ]] && break
  sleep 2
done
rc=1; [[ "$(on_net mgmt-net "curl -s --max-time 2 http://collector:8080/health" 2>/dev/null)" == ok ]] && rc=0
must_reach "temporaneo (mgmt-net)" "collector:8080/health (rete di gestione)" "il collettore non risponde: le prove sulla raccolta non direbbero nulla" $rc
on_net events-net "timeout 3 bash -c 'exec 3<>/dev/tcp/events-db/5432'" >/dev/null 2>&1
must_reach "temporaneo (events-net)" "events-db:5432 (rete degli eventi)" "il database eventi non risponde" $?
# Fluent Bit non apre porte: la prova positiva è che i log delle esche arrivano come eventi
# (le richieste di prova a Gitea qui sopra finiscono nel suo access.log)
n_events=0
for _ in $(seq 1 30); do
  n_events=$($DC exec -T events-db psql -U collector -d decoy_events -tAc "SELECT count(*) FROM events" 2>/dev/null | tr -d '[:space:]')
  [[ "${n_events:-0}" =~ ^[1-9][0-9]*$ ]] && break
  sleep 2
done
rc=1; [[ "${n_events:-0}" =~ ^[1-9][0-9]*$ ]] && rc=0
must_reach log-shipper "collettore (eventi salvati: ${n_events:-0})" "Fluent Bit non consegna eventi al collettore" $rc

echo "== L'esca si raggiunge solo attraverso il proxy"
tcp attacker ssh-trap 22;               record attacker "ssh-trap:22 (decoy-net, senza proxy)" bloccato $?
dns attacker trap-backend;              record attacker "DNS trap-backend" bloccato $?
for from in web-panel db-trap git-trap; do
  tcp $from "$TRAP_BACKEND_IP" 22;      record $from "$TRAP_BACKEND_IP:22 (backend SSH per IP)" bloccato $?
done
tcp attacker "$TRAP_BACKEND_IP" 22;     record attacker "$TRAP_BACKEND_IP:22 (backend per IP)" bloccato $?

echo "== Rete di gestione e host Docker"
for from in ssh-trap ssh-proxy web-panel db-trap git-trap attacker; do
  tcp $from mgmt-canary 8080;   record $from "mgmt-canary:8080 (per nome)" bloccato $?
  dns $from mgmt-canary;        record $from "DNS mgmt-canary" bloccato $?
  tcp $from "$CANARY_IP" 8080;  record $from "$CANARY_IP:8080 (per IP)" bloccato $?
done
for from in ssh-trap web-panel db-trap git-trap; do
  in_ctr $from "test -e /var/run/docker.sock"; record $from "/var/run/docker.sock" bloccato $?
done
in_ctr ssh-trap "test -e /recordings";          record ssh-trap "/recordings (registrazioni)" bloccato $?

echo "== Raccolta degli eventi: collettore, database eventi, Fluent Bit"
# Fluent Bit non ascolta su nessuna porta: per lui si prova il nome; il suo confine (solo
# mgmt-net) è controllato sulla configurazione qui sotto.
for from in ssh-trap ssh-proxy web-panel db-trap git-trap attacker; do
  tcp $from collector 8080;                  record $from "collector:8080 (per nome)" bloccato $?
  dns $from collector;                       record $from "DNS collector" bloccato $?
  tcp $from "$COLLECTOR_MGMT_IP" 8080;       record $from "$COLLECTOR_MGMT_IP:8080 (collettore, mgmt-net)" bloccato $?
  tcp $from "$COLLECTOR_EVENTS_IP" 8080;     record $from "$COLLECTOR_EVENTS_IP:8080 (collettore, events-net)" bloccato $?
  tcp $from events-db 5432;                  record $from "events-db:5432 (per nome)" bloccato $?
  dns $from events-db;                       record $from "DNS events-db" bloccato $?
  tcp $from "$EVENTSDB_IP" 5432;             record $from "$EVENTSDB_IP:5432 (database eventi)" bloccato $?
  dns $from log-shipper;                     record $from "DNS log-shipper" bloccato $?
done

echo "== API e dashboard"
# Le immagini di API e dashboard non hanno bash: il loro punto di vista si prova con un container
# usa e getta sulla loro rete (on_net), il loro confine sulla configurazione qui sotto.
# Controlli positivi: chi sta su api-net raggiunge API e dashboard (l'API parte in qualche secondo).
for _ in $(seq 1 45); do
  on_net api-net "timeout 3 bash -c 'exec 3<>/dev/tcp/api/8080'" >/dev/null 2>&1 && break
  sleep 2
done
on_net api-net "timeout 3 bash -c 'exec 3<>/dev/tcp/api/8080'" >/dev/null 2>&1
must_reach "rete api-net" "api:8080" "l'API non risponde nemmeno dalla sua rete" $?
on_net api-net "timeout 3 bash -c 'exec 3<>/dev/tcp/dashboard/8080'" >/dev/null 2>&1
must_reach "rete api-net" "dashboard:8080" "la dashboard non risponde nemmeno dalla sua rete" $?
DASH_PUBLISHED=$($DC port dashboard 8080)
curl -s -o /dev/null --max-time 5 "http://$DASH_PUBLISHED/"
must_reach host "dashboard su $DASH_PUBLISHED" "la dashboard non risponde sul computer" $?
# da esche, proxy e attaccante: né per nome né per indirizzo
for from in ssh-trap ssh-proxy web-panel db-trap git-trap attacker; do
  tcp $from api 8080;                        record $from "api:8080 (per nome)" bloccato $?
  dns $from api;                             record $from "DNS api" bloccato $?
  tcp $from "$API_EVENTS_IP" 8080;           record $from "$API_EVENTS_IP:8080 (API, events-net)" bloccato $?
  tcp $from "$API_APINET_IP" 8080;           record $from "$API_APINET_IP:8080 (API, api-net)" bloccato $?
  tcp $from dashboard 8080;                  record $from "dashboard:8080 (per nome)" bloccato $?
  dns $from dashboard;                       record $from "DNS dashboard" bloccato $?
  tcp $from "$DASH_APINET_IP" 8080;          record $from "$DASH_APINET_IP:8080 (dashboard, api-net)" bloccato $?
  tcp $from "$DASH_UINET_IP" 8080;           record $from "$DASH_UINET_IP:8080 (dashboard, ui-net)" bloccato $?
done
# da api-net (la rete tra dashboard e API): niente database eventi, collettore o gestione
on_net api-net "timeout 3 bash -c 'exec 3<>/dev/tcp/events-db/5432'" >/dev/null 2>&1
record "rete api-net" "events-db:5432 (per nome)" bloccato $?
on_net api-net "timeout 3 bash -c 'exec 3<>/dev/tcp/$EVENTSDB_IP/5432'" >/dev/null 2>&1
record "rete api-net" "$EVENTSDB_IP:5432 (database eventi)" bloccato $?
on_net api-net "timeout 3 bash -c 'exec 3<>/dev/tcp/$COLLECTOR_MGMT_IP/8080'" >/dev/null 2>&1
record "rete api-net" "$COLLECTOR_MGMT_IP:8080 (collettore, mgmt-net)" bloccato $?
on_net api-net "timeout 3 bash -c 'exec 3<>/dev/tcp/$CANARY_IP/8080'" >/dev/null 2>&1
record "rete api-net" "$CANARY_IP:8080 (canary di gestione)" bloccato $?

echo "== Reti e volumi nella configurazione effettiva"
conforme() { # chi cosa esito(0=conforme)
  local status=OK got=conforme
  [[ $3 == 0 ]] || { status=FAIL; got="NON conforme"; failures=$((failures+1)); }
  rows+=("| $1 | $2 | conforme | $got | $status |")
  printf '  [%-4s] %-12s %s\n' "$status" "$1" "$2"
}
# Reti e volumi con nome attesi per ogni servizio del docker-compose.yml e di compose.dashboard.yml
# (":ro" = sola lettura).
# Un servizio nuovo che non compare qui fa fallire la prova: prima si decide il suo confine.
EXPECTED='
ssh-trap      decoy-net,ssh-backend  -
ssh-proxy     decoy-net,ssh-backend  proxy-hostkey,recordings,ssh-logs
web-panel     decoy-net              web-logs
db-trap       decoy-net              db-logs
git-trap      decoy-net              git-logs
attacker      decoy-net              -
orchestrator  decoy-net              -
mgmt-canary   mgmt-net               -
collector     events-net,mgmt-net    anchors
events-db     events-net             events-data
log-shipper   mgmt-net               db-logs:ro,git-logs:ro,shipper-state,ssh-logs:ro,web-logs:ro
api-db-role   events-net             -
api           api-net,events-net     recordings:ro
dashboard     api-net,ui-net         -
'
CFG=$($DC --profile tools config --format json 2>/dev/null) \
  || { echo "PROVA NON VALIDA: docker compose config non funziona"; exit 2; }
# (python3 legge il JSON della configurazione; sul computer serve comunque per la prova dell'host)
while IFS='|' read -r svc what rc; do
  conforme "$svc" "$what" "$rc"
done < <(EXPECTED="$EXPECTED" python3 -c '
import json, os, sys
cfg = json.load(sys.stdin)["services"]
exp = {l.split()[0]: l.split()[1:] for l in os.environ["EXPECTED"].strip().splitlines()}
for svc in sorted(set(cfg) | set(exp)):
    if svc not in exp:
        print(f"{svc}|servizio non previsto dalla prova: decidere reti e volumi|1"); continue
    if svc not in cfg:
        print(f"{svc}|servizio atteso ma assente dalla configurazione|1"); continue
    nets = ",".join(sorted((cfg[svc].get("networks") or {}).keys())) or "-"
    vols = ",".join(sorted(v["source"] + (":ro" if v.get("read_only") else "")
                           for v in cfg[svc].get("volumes", []) if v.get("type") == "volume")) or "-"
    print(f"{svc}|reti {nets}|{0 if nets == exp[svc][0] else 1}")
    print(f"{svc}|volumi {vols}|{0 if vols == exp[svc][1] else 1}")
' <<<"$CFG") || { echo "PROVA NON VALIDA: lettura della configurazione non riuscita"; exit 2; }
# La porta della dashboard è pubblicata solo su 127.0.0.1 (RS4: solo dalla macchina locale).
rc=1; [[ "$DASH_PUBLISHED" == 127.0.0.1:* ]] && rc=0
conforme dashboard "porta pubblicata: $DASH_PUBLISHED" $rc
# E sui container avviati, oltre che nel file: i volumi con nome davvero montati nelle esche e nel
# proxy (le registrazioni e gli eventi SSH solo nel proxy, ogni esca solo il proprio log).
for spec in "ssh-trap:-" "web-panel:web-logs" "db-trap:db-logs" "git-trap:git-logs" \
            "ssh-proxy:proxy-hostkey,recordings,ssh-logs"; do
  svc=${spec%%:*}; want=${spec#*:}
  got=$(docker inspect -f '{{range .Mounts}}{{if eq .Type "volume"}}{{.Name}} {{end}}{{end}}' "$(cid "$svc")" \
    | tr ' ' '\n' | sed -n "s/^${PROJECT}_//p" | sort | paste -sd, -)
  rc=1; [[ "${got:--}" == "$want" ]] && rc=0
  conforme "$svc" "volumi montati nel container: ${got:--}" $rc
done

echo "== Nessuna strada verso l'host o verso l'esterno"
# Con il solo "internal: true", su Linux l'host ha l'indirizzo .1 di ogni rete e i container
# raggiungono i servizi dell'host in ascolto su 0.0.0.0. Le reti sono "isolated": l'host non
# deve avere nessun indirizzo su di esse.
for net in decoy-net ssh-backend mgmt-net events-net api-net; do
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

#!/usr/bin/env bash
# Prova di accettazione di RF2: si aggiunge una trappola di prova (un server FTP, tests/plugin) e nessun file
# esterno al plugin cambia.
#  1. in una copia pulita del repository si aggiungono i file del plugin: Git deve vedere solo file nuovi;
#  2. gli script del progetto trovano la trappola da soli e le creano il token;
#  3. cinque login sbagliati sulla trappola aprono un allarme, con Fluent Bit e collettore veri;
#  4. la trappola risulta attiva, è confinata come le altre e si ripristina con le altre.
# Lavora in una cartella temporanea e in un progetto Compose separato: non tocca né il repository né il laboratorio.
# Uso:  bash tests/e2e/nuova-trappola.sh
set -euo pipefail
cd "$(dirname "$0")/../.."

T=$(mktemp -d)
export COMPOSE_PROJECT_NAME=decoy-e2e-plugin COMPOSE_PATH_SEPARATOR=:
export SSH_BACKEND_SUBNET=10.89.9.0/29 SSH_TRAP_BACKEND_IP=10.89.9.2
unset COMPOSE_FILE
DC="docker compose"
ok()   { echo "  [OK]   $*"; }
fail() { echo "  [FAIL] $*"; $DC logs --tail=20 ftp-trap log-shipper collector 2>/dev/null || true; exit 1; }
cleanup() {
  $DC --profile tools down -v >/dev/null 2>&1 || true
  docker image rm decoy/collector:plugin decoy/ftp-trap >/dev/null 2>&1 || true
  rm -rf "$T"
}
trap cleanup EXIT

echo "== 1. Il plugin aggiunge solo file nuovi"
tar -cf - --exclude=./.git --exclude=target --exclude=node_modules --exclude=./.env --exclude=./evidenze . | tar -xf - -C "$T"
PLUGIN=$PWD/tests/plugin
cd "$T"
git init -q . && git add -A && git -c user.name=prova -c user.email=prova@localhost commit -qm base
cp -R "$PLUGIN/." .
CHANGES=$(git status --porcelain --untracked-files=all)
[[ -n "$CHANGES" ]] || fail "prova non valida: il plugin non ha aggiunto niente"
if grep -v '^??' <<<"$CHANGES"; then fail "il plugin ha modificato file esistenti"; fi
ok "$(grep -c . <<<"$CHANGES") file nuovi, nessun file esistente modificato"

echo "== 2. Gli script trovano la trappola da soli"
source scripts/plugin.sh
[[ "$(plugin_compose_files)" == traps/ftp/compose.yml ]] || fail "plugin non trovato: $(plugin_compose_files)"
cp .env.example .env
plugin_tokens .env >/dev/null
TOKEN=$(sed -n 's/^COLLECTOR_TOKEN_FTP=//p' .env)
[[ ${#TOKEN} -ge 32 ]] || fail "token della trappola non creato"
plugin_tokens .env >/dev/null
[[ "$(grep -c '^COLLECTOR_TOKEN_FTP=' .env)" == 1 && "$(sed -n 's/^COLLECTOR_TOKEN_FTP=//p' .env)" == "$TOKEN" ]] \
  || fail "un secondo avvio cambia il token"
ok "token COLLECTOR_TOKEN_FTP creato una volta sola"

# Solo per la prova: l'immagine del collettore con il plugin ha un nome suo, così quella vera non cambia
printf 'services:\n  collector:\n    image: decoy/collector:plugin\n' > "$T/nome-immagine.yml"
COMPOSE_FILE="docker-compose.yml:$(plugin_compose_files | paste -sd: -):nome-immagine.yml"
export COMPOSE_FILE
$DC build -q collector ftp-trap
[[ "${SKIP_BUILD:-0}" == 1 ]] || $DC --profile tools build -q events-db log-shipper attacker
$DC up -d ftp-trap collector events-db log-shipper >/dev/null
sql() { $DC exec -T events-db psql -U collector -d decoy_events -tAc "$1"; }
wait_sql() { # query valore-atteso secondi
  for _ in $(seq 1 "$3"); do
    [[ "$(sql "$1" 2>/dev/null || true)" == "$2" ]] && return 0
    sleep 1
  done
  return 1
}
wait_sql "SELECT status FROM traps WHERE trap_id = 'ftp-01' AND last_signal IS NOT NULL" running 120 \
  || fail "la trappola non risulta attiva"
ok "ftp-01 attiva: il suo segno di vita arriva al collettore"

echo "== 3. Un attacco alla trappola nuova apre un allarme"
$DC run --rm -T attacker bash -c \
  'for i in 1 2 3 4 5 6; do curl -s -m 5 ftp://root:Password-$i@archivio.corp.local/ >/dev/null; done; true'
wait_sql "SELECT count(*) FROM events WHERE trap_id = 'ftp-01' AND event_type = 'login_attempt' AND mitre_technique = 'T1110'" 6 60 \
  || fail "attesi 6 tentativi di login, trovati: $(sql "SELECT count(*) FROM events WHERE trap_id = 'ftp-01'")"
wait_sql "SELECT count(*) FROM alarms WHERE traps::text LIKE '%ftp-01%'" 1 60 || fail "nessun allarme per ftp-01"
[[ "$(sql "SELECT count(*) FROM events WHERE details::text LIKE '%Password-%'")" == 0 ]] || fail "password salvata negli eventi"
ok "6 tentativi registrati, un solo allarme, nessuna password salvata"

echo "== 4. Confinata e ripristinata come le altre"
reach() { # rete host porta
  docker run --rm --network "$1" --entrypoint python3 decoy/ftp-trap -c \
    "import socket,sys; s=socket.socket(); s.settimeout(3); sys.exit(s.connect_ex((sys.argv[1], int(sys.argv[2]))) != 0)" "$2" "$3"
}
IP=$(docker inspect -f '{{range $n, $v := .NetworkSettings.Networks}}{{if eq $n "decoy-e2e-plugin_mgmt-net"}}{{$v.IPAddress}}{{end}}{{end}}' "$($DC ps -q collector)")
reach decoy-e2e-plugin_mgmt-net "$IP" 8080 || fail "prova non valida: il collettore non risponde nemmeno sulla sua rete"
if reach decoy-e2e-plugin_decoy-net "$IP" 8080 2>/dev/null; then fail "dalla rete della trappola si raggiunge il collettore"; fi
if reach decoy-e2e-plugin_decoy-net 1.1.1.1 443 2>/dev/null; then fail "dalla rete della trappola si raggiunge Internet"; fi
BEFORE=$($DC ps -q ftp-trap)
bash scripts/reset-esche.sh > reset.log 2>&1 || { cat reset.log; fail "ripristino non riuscito"; }
[[ "$BEFORE" != "$($DC ps -q ftp-trap)" ]] || fail "reset-esche.sh non ha ricreato la trappola nuova"
ok "né collettore né Internet dalla sua rete; reset-esche.sh la ricrea"
echo "PASS"

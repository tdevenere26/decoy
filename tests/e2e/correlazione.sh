#!/usr/bin/env bash
# Prova end-to-end della correlazione (RF11, RNF6): quattro visitatori, ciascuno dal suo container e
# quindi dal suo indirizzo, contemporaneamente sulle esche.
#  A. attacco web: SQL injection, download del documento con HT-01, uso di HT-01 sul database
#     -> UN allarme, origine A, percorso web-01 -> db-01;
#  B. pivot: login SSH, lettura di backup.conf e uso di HT-03 DALL'ESCA SSH (il database vede
#     l'indirizzo dell'esca, non quello di B) -> UN allarme, origine B, percorso ssh-01 -> db-01;
#  C. navigazione normale del pannello (login giusto, ricerca di un cognome con l'apostrofo, pagine,
#     logout) -> NESSUN allarme;
#  D. usa HT-01 senza averlo mai letto, subito dopo la visita di C (glielo ha passato A) -> l'uso
#     finisce nell'allarme di A, che lo ha letto: C, ultimo visitatore del pannello, resta fuori.
# Le catene non si mescolano. Progetto Compose separato ("decoy-e2e-cor", sottorete .10).
# Uso:  bash tests/e2e/correlazione.sh   (KEEP=1 per lasciarlo acceso, SKIP_BUILD=1 se già costruito)
set -euo pipefail
cd "$(dirname "$0")/../.."

export COMPOSE_PROJECT_NAME=decoy-e2e-cor
export SSH_BACKEND_SUBNET=10.89.10.0/29 SSH_TRAP_BACKEND_IP=10.89.10.2
ADMIN_PW="Admin-Cor-$RANDOM$RANDOM"
export DECOY_USERS="admin:$ADMIN_PW"
export DB_SUPERUSER_PASSWORD="cor-Super-$RANDOM$RANDOM"
export PANEL_DB_PASSWORD="cor-Panel-$RANDOM" HT01_DB_PASSWORD="HT01-cor-$RANDOM$RANDOM"
export GIT_DEPLOY_PASSWORD="Git-Cor-$RANDOM$RANDOM" HT02_CI_DB_PASSWORD="HT02-cor-$RANDOM$RANDOM"
export HT03_SSH_DB_PASSWORD="HT03-cor-$RANDOM$RANDOM" HT04_SSH_PASSWORD="HT04-cor-$RANDOM$RANDOM"
export EVENTS_DB_PASSWORD="cor-db-$RANDOM$RANDOM"
tok() { printf 'cor-%s-%s%s%s%s%s' "$1" "$RANDOM" "$RANDOM" "$RANDOM" "$RANDOM" "$RANDOM$RANDOM$RANDOM"; }
COLLECTOR_TOKEN_WEB=$(tok web) COLLECTOR_TOKEN_SSH=$(tok ssh) COLLECTOR_TOKEN_DB=$(tok db) COLLECTOR_TOKEN_GIT=$(tok git)
export COLLECTOR_TOKEN_WEB COLLECTOR_TOKEN_SSH COLLECTOR_TOKEN_DB COLLECTOR_TOKEN_GIT
DC="docker compose"
SSH_OPTS="-n -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR"
W=http://intranet.local
ok()   { echo "  [OK]   $*"; }
fail() { echo "  [FAIL] $*"; $DC logs --tail=20 collector; events_sql "SELECT alarm_id, attacker_ip, opened_by, traps FROM alarms" || true; exit 1; }
events_sql() { $DC exec -T events-db psql -U collector -d decoy_events -tAc "$1"; }
VISITORS=("$COMPOSE_PROJECT_NAME-visitatore-a" "$COMPOSE_PROJECT_NAME-visitatore-b" "$COMPOSE_PROJECT_NAME-visitatore-c" "$COMPOSE_PROJECT_NAME-visitatore-d")
# i container avviati con "run -d --name" non li toglie "down": vanno tolti a mano
cleanup() {
  [[ "${KEEP:-0}" == 1 ]] && return
  docker rm -f "${VISITORS[@]}" >/dev/null 2>&1 || true
  $DC --profile tools down -v >/dev/null 2>&1
}
trap cleanup EXIT

echo "== Avvio (progetto $COMPOSE_PROJECT_NAME)"
[[ "${SKIP_BUILD:-0}" == 1 ]] || $DC --profile tools build -q
$DC up -d ssh-trap ssh-proxy db-trap web-panel git-trap collector events-db log-shipper >/dev/null
docker rm -f "${VISITORS[@]}" >/dev/null 2>&1 || true   # resti di una prova interrotta
for v in "${VISITORS[@]}"; do
  $DC run -d --name "$v" attacker sleep 900 >/dev/null
done
A=${VISITORS[0]}; B=${VISITORS[1]}; C=${VISITORS[2]}; D=${VISITORS[3]}
# quattro visitatori che restano accesi per tutta la prova: ognuno ha il suo indirizzo
visitor() { docker exec "$1" bash -c "$2"; }
ip_of() { docker exec "$1" hostname -i | awk '{print $1}'; }
IP_A=$(ip_of "$A"); IP_B=$(ip_of "$B"); IP_C=$(ip_of "$C"); IP_D=$(ip_of "$D")
[[ "$(printf '%s\n' "$IP_A" "$IP_B" "$IP_C" "$IP_D" | sort -u | wc -l | tr -d ' ')" == 4 ]] || fail "indirizzi non distinti: $IP_A $IP_B $IP_C $IP_D"
for i in $(seq 1 60); do
  visitor "$C" "sshpass -p '$ADMIN_PW' ssh $SSH_OPTS admin@srv-backup-01 true" >/dev/null 2>&1 \
    && [[ "$(visitor "$C" "curl -s -o /dev/null -w '%{http_code}' --max-time 5 $W/login" 2>/dev/null || true)" == 200 ]] \
    && [[ "$(visitor "$C" "PGPASSWORD='$PANEL_DB_PASSWORD' psql -h db-prod.internal -U panel_app -d gestionale -tAc 'SELECT 1'" 2>/dev/null || true)" == 1 ]] \
    && break
  sleep 2; [[ $i == 60 ]] && fail "le esche non sono pronte"
done
# il controllo di prontezza ha fatto un login SSH da C: si aspetta che sia esaminato e si
# riparte con una pausa, così non conta nella prova della navigazione normale
sleep 15
ok "esche pronte; visitatori A=$IP_A B=$IP_B C=$IP_C D=$IP_D"

echo "== Le tre catene, contemporaneamente"
visitor "$A" "
  curl -s -c /tmp/j -o /dev/null -d 'username=l.caputo&password=Primavera26' $W/login
  curl -s -b /tmp/j -o /dev/null --get --data-urlencode \"q=zzz' UNION SELECT 0, username, password, ruolo FROM utenti_pannello --\" $W/clienti
  curl -s -b /tmp/j -o /dev/null --get --data-urlencode 'nome=accesso-db-backup.txt' $W/documenti/scarica
  PGPASSWORD='$HT01_DB_PASSWORD' psql -h db-prod.internal -U backup -d gestionale -tAc 'select count(*) from clienti' >/dev/null" &
visitor "$B" "sshpass -p '$ADMIN_PW' ssh $SSH_OPTS admin@srv-backup-01 \
  'P=\$(grep ^DB_PASSWORD= /opt/backup/backup.conf | cut -d= -f2); PGPASSWORD=\$P psql -h db-prod.internal -U backup_job -d gestionale -tAc \"select 1\" >/dev/null'" &
visitor "$C" "
  curl -s -c /tmp/j -o /dev/null -d 'username=l.caputo&password=Primavera26' $W/login
  curl -s -b /tmp/j -o /dev/null $W/clienti
  curl -s -b /tmp/j -o /dev/null --get --data-urlencode 'q=Rossi' $W/clienti
  curl -s -b /tmp/j -o /dev/null --get --data-urlencode \"q=D'Amico\" $W/clienti
  curl -s -b /tmp/j -o /dev/null $W/documenti
  curl -s -b /tmp/j -o /dev/null $W/logout" &
wait
# C è stato l'ultimo a visitare il pannello: solo adesso D usa il token letto da A
visitor "$C" "curl -s -o /dev/null $W/login"
sleep 1
visitor "$D" "PGPASSWORD='$HT01_DB_PASSWORD' psql -h db-prod.internal -U backup -d gestionale -tAc 'select 1' >/dev/null"
ok "catene eseguite"

# allarmi attesi: uno con origine A che tocca web-01 e db-01, uno con origine B che tocca
# ssh-01 e db-01. Correlazione ogni 2 s, dopo 10 s di attesa: fino a 90 s.
for i in $(seq 1 90); do
  [[ "$(events_sql "SELECT count(*) FROM alarms WHERE attacker_ip IN ('$IP_A','$IP_B') AND traps ? 'db-01'")" == 2 ]] && break
  sleep 1
done
sleep 15   # gli eventi della navigazione di C e la chiusura della sessione di B
row() { events_sql "SELECT count(*) || '|' || coalesce(string_agg(traps::text || '|' || opened_by, ';'), '') FROM alarms WHERE attacker_ip = '$1'"; }

r=$(row "$IP_A")
[[ "$r" == '1|["web-01", "db-01"]|sql_injection' ]] && ok "A: un allarme, aperto dalla SQL injection, percorso web-01 -> db-01" || fail "A: $r"
ht=$(events_sql "SELECT e.honeytoken_id FROM events e JOIN alarms a ON a.alarm_id = e.alarm_id WHERE a.attacker_ip = '$IP_A' AND e.source_ip = '$IP_A' AND e.event_type = 'honeytoken_used'")
[[ "$ht" == HT-01 ]] && ok "A: nell'allarme c'è l'uso di HT-01" || fail "A: honeytoken nell'allarme: '$ht'"

r=$(row "$IP_B")
[[ "$r" == '1|["ssh-01", "db-01"]|honeytoken_read' ]] && ok "B: un allarme, aperto dalla lettura di HT-03, percorso ssh-01 -> db-01" || fail "B: $r"
piv=$(events_sql "SELECT e.source_ip FROM events e JOIN alarms a ON a.alarm_id = e.alarm_id WHERE a.attacker_ip = '$IP_B' AND e.honeytoken_id = 'HT-03'")
[[ -n "$piv" && "$piv" != "$IP_B" ]] && ok "B: HT-03 usato dall'esca SSH ($piv), legato comunque a B" || fail "B: HT-03 da '$piv'"
open=$(events_sql "SELECT count(*) FROM events e JOIN alarms a ON a.alarm_id = e.alarm_id WHERE a.attacker_ip = '$IP_B' AND e.event_type = 'ssh_session_state'")
[[ "$open" == 4 ]] && ok "B: connessione, apertura, chiusura e fine della sessione SSH nello stesso allarme" || fail "B: stati di sessione nell'allarme: $open"

r=$(row "$IP_C")
[[ "$r" == '0|' ]] && ok "C: navigazione normale, nessun allarme" || fail "C: $r"
r=$(events_sql "SELECT a.attacker_ip FROM events e LEFT JOIN alarms a ON a.alarm_id = e.alarm_id WHERE e.source_ip = '$IP_D' AND e.honeytoken_id = 'HT-01'")
[[ "$r" == "$IP_A" ]] && ok "D: HT-01 usato da D sta nell'allarme di A, che lo aveva letto" || fail "D: uso di HT-01 attribuito a '$r'"
r=$(row "$IP_D")
[[ "$r" == '0|' ]] && ok "D: nessun allarme separato" || fail "D: $r"
mix=$(events_sql "SELECT count(*) FROM events e JOIN alarms a ON a.alarm_id = e.alarm_id WHERE e.source_ip IN ('$IP_A','$IP_B','$IP_C') AND e.source_ip <> a.attacker_ip")
[[ "$mix" == 0 ]] && ok "nessun evento di un visitatore nell'allarme di un altro" || fail "$mix eventi in un allarme non loro"
n=$(events_sql "SELECT count(*) FROM alarms")
[[ "$n" == 2 ]] && ok "in tutto 2 allarmi" || fail "allarmi totali: $n"

echo "PASS"

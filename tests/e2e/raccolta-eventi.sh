#!/usr/bin/env bash
# Prova end-to-end del passo 8 (RF9, RS3): dagli attacchi sulle quattro esche agli eventi nel
# database eventi, SENZA nessun invio a mano. Le esche scrivono i loro log, Fluent Bit
# (log-shipper) li legge dai volumi in sola lettura e li invia al collettore con un token per
# sorgente, il collettore li traduce e li salva.
#  1. attacco su pannello web, database esca (HT-01/02/03), Gitea e SSH;
#  2. ogni azione compare come evento, con l'origine giusta e l'IP dell'attaccante;
#  3. nessuna riga respinta dal collettore né scartata da Fluent Bit;
#  4. riavviando Fluent Bit, e facendogli rileggere tutti i log da capo, non si creano doppioni;
#  5. con il collettore spento le righe non si perdono: arrivano quando torna; anche se nel
#     frattempo Gitea viene ricreato, il suo log non si svuota e la riga arriva una volta sola;
#  6. l'attaccante (rete delle esche) non raggiunge né il collettore né Fluent Bit.
# Progetto Compose separato ("decoy-e2e-ev", sottorete .8): non tocca il laboratorio.
# Uso:  bash tests/e2e/raccolta-eventi.sh   (KEEP=1 per lasciarlo acceso, SKIP_BUILD=1 se già costruito)
set -euo pipefail
cd "$(dirname "$0")/../.."

export COMPOSE_PROJECT_NAME=decoy-e2e-ev
export SSH_BACKEND_SUBNET=10.89.8.0/29 SSH_TRAP_BACKEND_IP=10.89.8.2
ADMIN_PW="Admin-Ev-$RANDOM$RANDOM"
export DECOY_USERS="admin:$ADMIN_PW"
export DB_SUPERUSER_PASSWORD="e2e-Super-$RANDOM$RANDOM"
export PANEL_DB_PASSWORD="e2e-Panel-$RANDOM" HT01_DB_PASSWORD="HT01-ev-$RANDOM$RANDOM"
export GIT_DEPLOY_PASSWORD="Git-Deploy-$RANDOM$RANDOM" HT02_CI_DB_PASSWORD="HT02-ev-$RANDOM$RANDOM"
export HT03_SSH_DB_PASSWORD="HT03-ev-$RANDOM$RANDOM"
export HT04_SSH_PASSWORD="HT04-ev-$RANDOM$RANDOM"
export EVENTS_DB_PASSWORD="ev-db-$RANDOM$RANDOM"
tok() { printf 'ev-%s-%s%s%s%s%s' "$1" "$RANDOM" "$RANDOM" "$RANDOM" "$RANDOM" "$RANDOM$RANDOM$RANDOM"; }
COLLECTOR_TOKEN_WEB=$(tok web) COLLECTOR_TOKEN_SSH=$(tok ssh) COLLECTOR_TOKEN_DB=$(tok db) COLLECTOR_TOKEN_GIT=$(tok git)
export COLLECTOR_TOKEN_WEB COLLECTOR_TOKEN_SSH COLLECTOR_TOKEN_DB COLLECTOR_TOKEN_GIT
DC="docker compose"
SSH_OPTS="-n -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR"
ok()   { echo "  [OK]   $*"; }
fail() { echo "  [FAIL] $*"; $DC logs --tail=15 log-shipper collector; exit 1; }
attacker() { $DC run --rm -T attacker bash -c "$1"; }
events_sql() { $DC exec -T events-db psql -U collector -d decoy_events -tAc "$1"; }
cleanup() { [[ "${KEEP:-0}" == 1 ]] || $DC --profile tools down -v >/dev/null 2>&1; }
trap cleanup EXIT

# Attende che compaia almeno un evento che soddisfa la condizione SQL (fino a 60 s)
wait_event() {
  local i
  for i in $(seq 1 60); do
    [[ "$(events_sql "SELECT count(*) FROM events WHERE $1")" -ge 1 ]] && return 0
    sleep 1
  done
  return 1
}
# Attende che non arrivino più eventi: numero fermo per 10 secondi di fila, più dell'attesa tra
# due tentativi di Fluent Bit (scheduler.cap in log-shipper/fluent-bit.conf). Serve perché le
# righe scritte mentre il collettore si avviava aspettano in coda il tentativo successivo.
wait_quiet() {
  local i n last=-1 still=0
  for i in $(seq 1 90); do
    n=$(events_sql "SELECT count(*) FROM events")
    if [[ "$n" == "$last" ]]; then still=$((still + 1)); else still=0; last=$n; fi
    [[ "$still" -ge 10 ]] && return 0
    sleep 1
  done
  return 1
}
# l'evento atteso c'è, ed è attribuito alla trappola giusta e all'IP dell'attaccante
expect() { # descrizione condizione
  if wait_event "$2 AND source_ip = '$ATTACKER_IP'"; then ok "$1"; else fail "manca l'evento: $1"; fi
}

echo "== Avvio di esche, proxy, collettore, database eventi e Fluent Bit (progetto $COMPOSE_PROJECT_NAME)"
[[ "${SKIP_BUILD:-0}" == 1 ]] || $DC --profile tools build -q
$DC up -d ssh-trap ssh-proxy db-trap web-panel git-trap collector events-db log-shipper >/dev/null
for i in $(seq 1 60); do
  attacker "sshpass -p '$ADMIN_PW' ssh $SSH_OPTS admin@srv-backup-01 true" >/dev/null 2>&1 \
    && [[ "$(attacker "PGPASSWORD='$PANEL_DB_PASSWORD' psql -h db-prod.internal -U panel_app -d gestionale -tAc 'SELECT 1'" 2>/dev/null || true)" == 1 ]] \
    && [[ "$(attacker "curl -s -o /dev/null -w '%{http_code}' --max-time 5 http://intranet.local/login" 2>/dev/null || true)" == 200 ]] \
    && [[ "$(attacker "curl -s -o /dev/null -w '%{http_code}' --max-time 5 http://git.corp.local:3000/api/healthz" 2>/dev/null || true)" == 200 ]] \
    && break
  sleep 2; [[ $i == 60 ]] && fail "le esche non sono pronte"
done
wait_event "trap_id = 'ssh-01'" || fail "nessun evento arriva al collettore"
ok "esche pronte; i primi eventi arrivano al database senza invii a mano"

echo "== 1. Attacco sulle quattro esche"
ATTACKER_IP=$(attacker "bash -s" <<EOS 2>/dev/null | tail -1
W=http://intranet.local
curl -s -o /dev/null -A 'sqlmap/1.8' -d 'username=admin&password=admin123' \$W/login
curl -s -c /tmp/j -o /dev/null -d 'username=l.caputo&password=Primavera26' \$W/login
curl -s -b /tmp/j -o /dev/null --get --data-urlencode "q=zzz' UNION SELECT 0, username, password, ruolo FROM utenti_pannello --" \$W/clienti
curl -s -b /tmp/j -o /dev/null --get --data-urlencode 'nome=../../../etc/passwd' \$W/documenti/scarica
PGPASSWORD='$HT01_DB_PASSWORD' psql -h db-prod.internal -U backup -d gestionale -tAc 'select 1' >/dev/null
PGPASSWORD='$HT02_CI_DB_PASSWORD' psql -h db-prod.internal -U ci_deploy -d gestionale -tAc 'select 1' >/dev/null
PGPASSWORD='$HT03_SSH_DB_PASSWORD' psql -h db-prod.internal -U backup_job -d gestionale -tAc 'select 1' >/dev/null
PGPASSWORD=sbagliata psql -h db-prod.internal -U backup -d gestionale -tAc 'select 1' >/dev/null 2>&1 || true
cd /tmp && git clone -q http://deploy:$GIT_DEPLOY_PASSWORD@git.corp.local:3000/infra/deploy-pipeline.git r
sshpass -p sbagliata ssh $SSH_OPTS -o NumberOfPasswordPrompts=1 deploy@srv-backup-01 id >/dev/null 2>&1 || true
sshpass -p '$ADMIN_PW' ssh $SSH_OPTS admin@srv-backup-01 'cat /opt/backup/backup.conf' >/dev/null
sshpass -p '$HT04_SSH_PASSWORD' ssh $SSH_OPTS svc-backup@srv-backup-01 id >/dev/null
printf 'hostname\nexit\n' | sshpass -p '$ADMIN_PW' ssh -T -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR admin@srv-backup-01 >/dev/null
hostname -i | awk '{print \$1}'
EOS
)
[[ "$ATTACKER_IP" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "attacco non completato (indirizzo: '$ATTACKER_IP')"
ok "attacco eseguito dall'indirizzo $ATTACKER_IP"

echo "== 2. Gli eventi nel database, con l'origine giusta"
expect "web-01: login fallito con user-agent sqlmap" "trap_id = 'web-01' AND event_type = 'login_attempt' AND fingerprint->>'user_agent' = 'sqlmap/1.8'"
expect "web-01: SQL injection nella ricerca" "trap_id = 'web-01' AND event_type = 'sql_injection'"
expect "web-01: path traversal verso /etc/passwd" "trap_id = 'web-01' AND event_type = 'path_traversal'"
for ht in HT-01 HT-02 HT-03; do
  expect "db-01: uso di $ht" "trap_id = 'db-01' AND event_type = 'honeytoken_used' AND honeytoken_id = '$ht'"
done
expect "db-01: password sbagliata" "trap_id = 'db-01' AND event_type = 'login_attempt'"
expect "git-01: clone di infra/deploy-pipeline" "trap_id = 'git-01' AND event_type = 'git_access' AND details->>'repository' = 'infra/deploy-pipeline'"
expect "ssh-01: login SSH sbagliato" "trap_id = 'ssh-01' AND event_type = 'login_attempt' AND details->>'username' = 'deploy'"
expect "ssh-01: login con l'account honeytoken svc-backup (uso di HT-04)" "trap_id = 'ssh-01' AND event_type = 'honeytoken_used' AND honeytoken_id = 'HT-04'"
expect "ssh-01: riga digitata nella shell, dal vivo (RF31)" "trap_id = 'ssh-01' AND event_type = 'ssh_command' AND details->>'stream' = 'input' AND details->>'text' = 'hostname'"
expect "ssh-01: output del comando, dal vivo (RF31)" "trap_id = 'ssh-01' AND event_type = 'ssh_command' AND details->>'stream' = 'output' AND details->>'text' LIKE '%DB_HOST=db-prod.internal%'"
expect "ssh-01: comando con registrazione" "trap_id = 'ssh-01' AND event_type = 'ssh_session_state' AND details->>'command' = 'cat /opt/backup/backup.conf'"
wrong=$(events_sql "SELECT count(*) FROM events WHERE trap_type <> split_part(trap_id, '-', 1)")
[[ "$wrong" == 0 ]] || fail "$wrong eventi con trap_type diverso dalla trappola"
ok "ogni evento ha il tipo della sua trappola"

echo "== 2b. Tempo dall'esca al database (RNF1)"
# il più veloce di tre tentativi: conta il percorso, non un rallentamento passeggero della macchina.
# Dal database alla dashboard passa al massimo un altro secondo (dashboard.sh, punto 3b)
best=99
for n in 1 2 3; do
  attacker "curl -s -o /dev/null http://intranet.local/tempo-$n-$$" >/dev/null 2>&1
  for _ in $(seq 1 50); do
    t=$(events_sql "SELECT round(extract(epoch FROM clock_timestamp() - timestamp_), 1) FROM events WHERE details::text LIKE '%/tempo-$n-$$%' LIMIT 1")
    [[ -n "$t" ]] && break
    sleep 0.2
  done
  [[ -n "$t" ]] || fail "evento della misura $n non arrivato"
  if awk "BEGIN {exit !($t < $best)}"; then best=$t; fi
done
awk "BEGIN {exit !($best <= 2)}" || fail "dall'esca al database $best s: con l'ultimo secondo si superano i 3 (RNF1)"
ok "dall'esca al database in $best s"

echo "== 3. Nessuna riga respinta"
rej=$($DC logs collector 2>&1 | grep -c 'respinta' || true)
[[ "$rej" == 0 ]] || { $DC logs collector 2>&1 | grep respinta | head -5; fail "$rej righe respinte dal collettore"; }
# se il collettore risponde 4xx (per esempio 401), Fluent Bit scarta le righe e non le rimanda
lost=$($DC logs log-shipper 2>&1 | grep -c 'will not be retried' || true)
[[ "$lost" == 0 ]] || fail "Fluent Bit ha scartato $lost blocchi di righe: eventi persi"
ok "il collettore non ha respinto nessuna riga e Fluent Bit non ne ha scartata nessuna"

echo "== 4. Riavvio di Fluent Bit: nessun doppione"
wait_quiet || fail "gli eventi continuano ad arrivare: impossibile confrontare prima e dopo il riavvio"
read -r before last_seq < <(events_sql "SELECT count(*) || ' ' || max(seq) FROM events")
same_events() { # descrizione (gli eventi devono essere ancora $before)
  local after; after=$(events_sql "SELECT count(*) FROM events")
  [[ "$after" == "$before" ]] && return 0
  events_sql "SELECT timestamp_, trap_id, event_type, source_ip FROM events WHERE seq > $last_seq ORDER BY seq"
  fail "$1: eventi $before -> $after (quelli in più sono elencati sopra)"
}
$DC restart log-shipper >/dev/null
sleep 10
same_events "dopo il riavvio"
ok "dopo il riavvio di Fluent Bit gli eventi restano $before"
# Il riavvio da solo non fa rileggere niente: Fluent Bit riparte da dove era arrivato. Per provare
# davvero i doppioni si cancella il segno di lettura (/state/*.db), così rimanda tutte le righe.
$DC stop log-shipper >/dev/null
docker run --rm --network none -v "${COMPOSE_PROJECT_NAME}_shipper-state:/state" decoy/attacker \
  bash -c 'rm -f /state/*.db*'
$DC start log-shipper >/dev/null
since=$(docker inspect -f '{{.State.StartedAt}}' "$($DC ps -q log-shipper)")
resent=0
for i in $(seq 1 30); do
  # il collettore risponde quante righe conosceva già: {"accepted":0,"duplicates":4,...}
  resent=$($DC logs --since "$since" log-shipper 2>&1 \
    | { grep -o '"duplicates":[0-9]*' || true; } | awk -F: '{s += $2} END {print s + 0}')
  [[ "$resent" -ge "$before" ]] && break
  sleep 1
done
same_events "dopo la rilettura completa"
[[ "$resent" -ge "$before" ]] || fail "Fluent Bit non ha rimandato tutte le righe: $resent su $before"
ok "rimandate da capo $resent righe già note: gli eventi restano $before, nessun doppione"

echo "== 5. Collettore spento: le righe aspettano e arrivano dopo"
$DC stop collector >/dev/null
attacker "curl -s -o /dev/null -A 'Collettore-Spento/1.0' -d 'username=admin&password=x' http://intranet.local/login"
sleep 5
$DC start collector >/dev/null
if wait_event "fingerprint->>'user_agent' = 'Collettore-Spento/1.0'"; then
  ok "l'evento avvenuto a collettore spento è arrivato quando il collettore è tornato"
else
  fail "l'evento avvenuto a collettore spento è andato perso"
fi

echo "== 5b. Collettore spento e Gitea ricreato: il log resta, la riga arriva una volta sola"
wait_quiet || fail "gli eventi continuano ad arrivare: impossibile contare prima della prova"
local_before=$(events_sql "SELECT count(*) FROM events WHERE trap_id = 'git-01' AND source_ip = '127.0.0.1'")
$DC stop collector >/dev/null
attacker "curl -s -o /dev/null -A 'Gitea-Ricreato/1.0' http://git.corp.local:3000/explore/repos"
# ricreato, non solo riavviato: dati di Gitea nuovi (preparazione da capo), volume dei log lo stesso
$DC up -d --force-recreate --no-deps git-trap >/dev/null
for i in $(seq 1 60); do
  [[ "$(attacker "curl -s -o /dev/null -w '%{http_code}' --max-time 5 http://git.corp.local:3000/api/healthz" 2>/dev/null || true)" == 200 ]] && break
  sleep 2; [[ $i == 60 ]] && fail "Gitea non riparte dopo la ricreazione"
done
$DC exec -T git-trap grep -q 'Gitea-Ricreato/1.0' /var/log/decoy/git/access.log \
  || fail "dopo la ricreazione di Gitea la riga scritta prima non è più nel log"
$DC start collector >/dev/null
wait_event "fingerprint->>'user_agent' = 'Gitea-Ricreato/1.0'" \
  || fail "la riga di Gitea scritta a collettore spento non è arrivata"
wait_quiet || fail "gli eventi continuano ad arrivare dopo la ricreazione di Gitea"
n=$(events_sql "SELECT count(*) FROM events WHERE fingerprint->>'user_agent' = 'Gitea-Ricreato/1.0'")
[[ "$n" == 1 ]] || fail "la riga di Gitea è diventata $n eventi"
local_after=$(events_sql "SELECT count(*) FROM events WHERE trap_id = 'git-01' AND source_ip = '127.0.0.1'")
[[ "$local_after" == "$local_before" ]] || fail "la preparazione di Gitea ha prodotto eventi ($local_before -> $local_after)"
ok "riga scritta a collettore spento ancora nel log dopo la ricreazione, arrivata una volta; nessun evento dalla preparazione"

echo "== 5c. Lo stato delle esche: attive senza traffico, ferme quando si spengono (RF12)"
status() { events_sql "SELECT string_agg(trap_id, ',' ORDER BY trap_id) FROM traps WHERE status = '$1'"; }
for i in $(seq 1 25); do [[ "$(status running)" == 'db-01,git-01,ssh-01,web-01' ]] && break; sleep 2; done
[[ "$(status running)" == 'db-01,git-01,ssh-01,web-01' ]] || fail "esche accese ma non tutte attive: $(status running)"
$DC stop web-panel ssh-trap db-trap git-trap >/dev/null
for i in $(seq 1 75); do [[ "$(status stopped)" == 'db-01,git-01,ssh-01,web-01' ]] && break; sleep 2; done
[[ "$(status stopped)" == 'db-01,git-01,ssh-01,web-01' ]] || fail "esche spente da due minuti ancora attive: $(status running)"
$DC start db-trap git-trap ssh-trap web-panel >/dev/null
for i in $(seq 1 60); do [[ "$(status running)" == 'db-01,git-01,ssh-01,web-01' ]] && break; sleep 2; done
[[ "$(status running)" == 'db-01,git-01,ssh-01,web-01' ]] || fail "esche riaccese ma non tutte attive: $(status running)"
[[ "$(events_sql "SELECT count(*) FROM events WHERE details::text LIKE '%heartbeat%'")" == 0 ]] || fail "un segnale di vita è diventato un evento"
ok "le quattro esche risultano attive da accese, ferme da spente e di nuovo attive; i segnali di vita non sono eventi"

echo "== 6. L'attaccante non raggiunge la raccolta"
if attacker "curl -s --max-time 5 http://collector:8080/health" >/dev/null 2>&1; then
  fail "dalla rete delle esche il collettore risponde"
fi
if attacker "getent hosts log-shipper || getent hosts collector || getent hosts events-db" >/dev/null 2>&1; then
  fail "dalla rete delle esche si risolvono i nomi della raccolta"
fi
ok "dalla rete delle esche collettore, Fluent Bit e database eventi non si raggiungono né si risolvono"

echo "PASS"

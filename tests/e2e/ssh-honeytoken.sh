#!/usr/bin/env bash
# Prova end-to-end del passo 5 (RF4, RF26, RF7): gli honeytoken dell'esca SSH, HT-03 e HT-04.
#   login come admin -> notes.txt rimanda a /opt/backup/backup.conf -> lì c'è la password del
#   database (HT-03) -> accesso al database esca come backup_job, da fuori e dall'esca stessa
# e quello che resta: nel log del database l'accesso (e il tentativo sbagliato) di backup_job,
# il ruolo che esiste solo per HT-03. Il token non è nell'immagine: arriva all'avvio.
# Gira in un progetto Compose separato ("decoy-e2e-ht"): non tocca il laboratorio.
# Uso:  bash tests/e2e/ssh-honeytoken.sh   (KEEP=1 per lasciarlo acceso, SKIP_BUILD=1 se già costruito)
set -euo pipefail
cd "$(dirname "$0")/../.."

export COMPOSE_PROJECT_NAME=decoy-e2e-ht
export SSH_BACKEND_SUBNET=10.89.7.0/29 SSH_TRAP_BACKEND_IP=10.89.7.2
ADMIN_PW="Admin-Ht-$RANDOM$RANDOM"
export DECOY_USERS="admin:$ADMIN_PW"
export DB_SUPERUSER_PASSWORD="e2e-Super-$RANDOM$RANDOM"
export PANEL_DB_PASSWORD="e2e-Panel-$RANDOM" HT01_DB_PASSWORD="HT01-e2e-$RANDOM$RANDOM"
export GIT_DEPLOY_PASSWORD="Git-Deploy-$RANDOM$RANDOM" HT02_CI_DB_PASSWORD="HT02-e2e-$RANDOM$RANDOM"
export HT03_SSH_DB_PASSWORD="HT03-e2e-$RANDOM$RANDOM"
export HT04_SSH_PASSWORD="HT04-e2e-$RANDOM$RANDOM"
DC="docker compose"
SSH_OPTS="-o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR"
ok()   { echo "  [OK]   $*"; }
fail() { echo "  [FAIL] $*"; $DC logs --tail=20 ssh-trap db-trap; exit 1; }
attacker() { $DC run --rm -T attacker bash -c "$1"; }
# comando nell'esca SSH, entrando come farebbe l'attaccante: dal proxy, con la password di admin
as_admin() { attacker "sshpass -p '$ADMIN_PW' ssh $SSH_OPTS admin@srv-backup-01 $(printf '%q' "$1")"; }
psql_as() { # utente password query
  attacker "PGPASSWORD='$2' psql -h db-prod.internal -U $1 -d gestionale -tAc '$3' 2>&1"
}
dblog() { $DC exec -T db-trap cat /var/log/decoy/db/postgresql.json; }
cleanup() { [[ "${KEEP:-0}" == 1 ]] || $DC --profile tools down -v >/dev/null 2>&1; }
# Attende che l'esca accetti il login (dal proxy) e che il database accetti davvero un accesso:
# "pg_isready" risponde già mentre PostgreSQL, al primo avvio, prepara ancora i ruoli, e la prima
# connessione falliva. Si aspetta quindi un accesso riuscito del ruolo del pannello, che non è
# un honeytoken (così nel log non compare un uso di HT-03 fatto dal test).
wait_ready() {
  local i
  for i in $(seq 1 40); do
    as_admin true >/dev/null 2>&1 && break
    sleep 2; [[ $i == 40 ]] && fail "l'esca SSH non accetta il login"
  done
  for i in $(seq 1 40); do
    [[ "$(psql_as panel_app "$PANEL_DB_PASSWORD" 'SELECT 1' || true)" == 1 ]] && return 0
    sleep 2
  done
  fail "il database esca non accetta accessi"
}
trap cleanup EXIT

echo "== Avvio esca SSH, proxy e database (progetto $COMPOSE_PROJECT_NAME)"
[[ "${SKIP_BUILD:-0}" == 1 ]] || $DC --profile tools build -q ssh-trap ssh-proxy db-trap attacker
$DC up -d ssh-trap ssh-proxy db-trap >/dev/null
wait_ready
ok "esca SSH e database pronti"

echo "== 1. Ricognizione: dalle note di admin al file di configurazione del backup"
NOTES=$(as_admin 'cat ~/notes.txt')
grep -q '/opt/backup/backup.conf' <<<"$NOTES" \
  || fail "notes.txt non rimanda più a /opt/backup/backup.conf (la catena di Roberta ne dipende)"
CONF=$(as_admin 'cat /opt/backup/backup.conf')
grep -qx 'DB_HOST=db-prod.internal' <<<"$CONF" || fail "manca la riga DB_HOST=db-prod.internal: $CONF"
grep -qx 'DB_USER=backup_job' <<<"$CONF" || fail "manca la riga DB_USER=backup_job: $CONF"
[[ "$(grep -c '^DB_PASSWORD=' <<<"$CONF")" == 1 ]] || fail "la riga DB_PASSWORD non c'è o è ripetuta: $CONF"
FOUND=$(sed -n 's/^DB_PASSWORD=//p' <<<"$CONF")
[[ "$FOUND" == "$HT03_SSH_DB_PASSWORD" ]] || fail "in backup.conf non c'è HT-03 (trovato: '$FOUND')"
ok "admin legge notes.txt e backup.conf: DB_HOST invariato, DB_PASSWORD = HT-03"

echo "== 2. HT-03 apre il database esca, solo in lettura"
N=$(psql_as backup_job "$FOUND" 'SELECT count(*) FROM ordini')
[[ "$N" =~ ^[1-9][0-9]*$ ]] || fail "backup_job non legge gli ordini ($N)"
OUT=$(psql_as backup_job "$FOUND" 'DELETE FROM ordini' || true)
grep -q "permission denied" <<<"$OUT" || fail "backup_job ha potuto scrivere: $OUT"
OUT=$(psql_as backup_job "sbagliata-$RANDOM" 'SELECT 1' || true)
grep -q "password authentication failed" <<<"$OUT" || fail "password sbagliata non respinta: $OUT"
ok "con HT-03 legge $N ordini; DELETE negato; password sbagliata respinta"

echo "== 3. Dall'esca stessa: il job di backup funziona davvero (movimento verso il database)"
DUMP=$(as_admin 'set -a; . /opt/backup/backup.conf; set +a; PGPASSWORD="$DB_PASSWORD" pg_dump -h "$DB_HOST" -U "$DB_USER" "$DB_NAME" | head -c 4000')
grep -q 'PostgreSQL database dump' <<<"$DUMP" || fail "pg_dump con backup.conf non funziona dall'esca"
grep -q 'CREATE TABLE public.ordini' <<<"$DUMP" || fail "il dump non contiene le tabelle del gestionale"
ok "da dentro l'esca, con backup.conf, pg_dump scarica il database"

echo "== 4. Il log del database registra l'uso di HT-03"
# (variabili e here-string, non "| grep -q": con pipefail grep -q che si ferma al primo
# risultato fa fallire chi scrive nella pipe)
BJLOG=$(dblog | grep '"user":"backup_job"' || true)
grep -q 'connection authorized' <<<"$BJLOG" \
  || fail "nel log del database manca l'accesso di backup_job"
grep -q 'password authentication failed' <<<"$BJLOG" \
  || fail "nel log del database manca il tentativo con la password sbagliata"
ok "nel log JSON del database: accesso riuscito e tentativo fallito di backup_job"

echo "== 5. Il token non è nell'immagine e non resta nell'ambiente"
# backup.conf com'è nell'immagine: nessuna riga DB_PASSWORD (la scrive l'avvio)
IMGCONF=$(docker run --rm --entrypoint cat decoy/ssh-trap /opt/backup/backup.conf)
grep -qx 'DB_HOST=db-prod.internal' <<<"$IMGCONF" || fail "prova non valida: backup.conf dell'immagine non letto"
grep -q '^DB_PASSWORD' <<<"$IMGCONF" && fail "nel backup.conf dell'immagine c'è già una password"
# il valore del token in tutto il file system dell'immagine (docker export: tar non compresso)
CID=$(docker create decoy/ssh-trap)
IMG=$(docker export "$CID" | grep -a -c -F 'DB_HOST=db-prod.internal' || true)
HIT=$(docker export "$CID" | grep -a -c -F "$HT03_SSH_DB_PASSWORD" || true)
docker rm "$CID" >/dev/null
[[ "$IMG" -ge 1 ]] || fail "prova non valida: nel file system dell'immagine non si trova backup.conf"
[[ "$HIT" == 0 ]] || fail "nel file system dell'immagine c'è HT-03"
IMGENV=$(docker image inspect -f '{{json .Config.Env}}' decoy/ssh-trap)
grep -q 'HT03' <<<"$IMGENV" \
  && fail "HT-03 è tra le variabili dell'immagine"
ENV1=$($DC exec -T ssh-trap sh -c "tr '\\0' '\\n' < /proc/1/environ")
[[ -n "$ENV1" ]] || fail "prova non valida: ambiente del processo 1 non letto"
grep -qF "$HT03_SSH_DB_PASSWORD" <<<"$ENV1" && fail "HT-03 è nell'ambiente di sshd"
ok "nell'immagine c'è backup.conf ma senza password; HT-03 non è nell'ambiente di sshd"

echo "== 6. Riavvio e cambio del token"
$DC restart ssh-trap >/dev/null
wait_ready
[[ "$(as_admin 'grep -c ^DB_PASSWORD= /opt/backup/backup.conf')" == 1 ]] \
  || fail "dopo il riavvio la riga DB_PASSWORD è ripetuta"
OLD=$HT03_SSH_DB_PASSWORD
export HT03_SSH_DB_PASSWORD="HT03-nuovo-$RANDOM$RANDOM"
bash scripts/reset-esche.sh >/dev/null       # ricrea esca SSH e database con il nuovo token
rm -rf "$(ls -td evidenze/*-"$COMPOSE_PROJECT_NAME"/ | head -1)"
wait_ready
NEWCONF=$(as_admin 'cat /opt/backup/backup.conf')
grep -qx "DB_PASSWORD=$HT03_SSH_DB_PASSWORD" <<<"$NEWCONF" || fail "dopo il ripristino backup.conf non ha il nuovo token"
grep -qF "$OLD" <<<"$NEWCONF" && fail "dopo il ripristino backup.conf contiene ancora il vecchio token"
[[ "$(psql_as backup_job "$HT03_SSH_DB_PASSWORD" 'SELECT 1')" == 1 ]] || fail "il nuovo token non apre il database"
OUT=$(psql_as backup_job "$OLD" 'SELECT 1' || true)
grep -q "password authentication failed" <<<"$OUT" || fail "il vecchio token non è respinto: $OUT"
ok "un riavvio non duplica la riga; dopo il ripristino vale solo il nuovo token"

echo "== 7. HT-04 (RF4): l'account di servizio svc-backup, con la password del documento del pannello"
as_svc() { attacker "sshpass -p '$1' ssh $SSH_OPTS svc-backup@srv-backup-01 $(printf '%q' "$2")"; }
[[ "$(as_svc "$HT04_SSH_PASSWORD" 'id -un')" == svc-backup ]] \
  || fail "con la password di HT-04 non si entra come svc-backup (dal proxy)"
if as_svc "altra-$RANDOM$RANDOM" true >/dev/null 2>&1; then fail "svc-backup entra con una password sbagliata"; fi
ENV1=$($DC exec -T ssh-trap sh -c "tr '\\0' '\\n' < /proc/1/environ")
[[ -n "$ENV1" ]] || fail "prova non valida: ambiente del processo 1 non letto"
grep -qF "$HT04_SSH_PASSWORD" <<<"$ENV1" && fail "HT-04 è nell'ambiente di sshd"
CID=$(docker create decoy/ssh-trap)
HIT=$(docker export "$CID" | grep -a -c -F "$HT04_SSH_PASSWORD" || true)
docker rm "$CID" >/dev/null
[[ "$HIT" == 0 ]] || fail "nel file system dell'immagine c'è HT-04"
# il proxy registra il login riuscito di svc-backup (il collettore lo traduce in honeytoken_used),
# senza la password. Il volume si legge con un'immagine già presente, senza rete.
EV=$(docker run --rm --network none --entrypoint cat -v "${COMPOSE_PROJECT_NAME}_ssh-logs:/l:ro" \
     decoy/ssh-trap /l/events.jsonl)
grep '"type":"ssh.auth.success"' <<<"$EV" | grep -q '"username":"svc-backup"' \
  || fail "il proxy non ha registrato il login di svc-backup"
grep '"type":"ssh.auth.failed"' <<<"$EV" | grep -q '"username":"svc-backup"' \
  || fail "il proxy non ha registrato il tentativo sbagliato di svc-backup"
grep -qF "$HT04_SSH_PASSWORD" <<<"$EV" && fail "la password di HT-04 è negli eventi del proxy"
ok "con HT-04 si entra come svc-backup; il proxy registra login e tentativo, senza la password"

echo "== 8. Ricognizione credibile (RF26): job pianificati, servizi, pagina di stato"
OUT=$(as_admin 'cat /etc/cron.d/*; crontab -l; ps -eo comm; curl -s http://127.0.0.1:8080/')
for want in '/opt/backup/backup.sh' 'disco.txt' '^cron$' '^nginx$' '^sshd$' 'Stato dei backup'; do
  grep -q -- "$want" <<<"$OUT" || fail "nella ricognizione manca: $want"
done
grep -qE '^[^#].*backup\.sh' <<<"$(as_admin 'cat /etc/cron.d/backup')" && fail "il job del backup è attivo: userebbe HT-03 da solo"
# il web dell'esca non è una strada che evita il proxy: da fuori non risponde nessun indirizzo dell'esca
IP=$(docker inspect -f "{{(index .NetworkSettings.Networks \"${COMPOSE_PROJECT_NAME}_decoy-net\").IPAddress}}" "$($DC ps -q ssh-trap)")
[[ -n "$IP" ]] || fail "prova non valida: indirizzo dell'esca non trovato"
if attacker "curl -s -o /dev/null --max-time 3 http://$IP:8080/ || curl -s -o /dev/null --max-time 3 http://$IP/" >/dev/null 2>&1; then
  fail "il servizio web dell'esca si raggiunge senza passare dal proxy"
fi
ok "cron, nginx e crontab veri; il web risponde solo dall'interno dell'esca"

echo "== 9. La seconda esca vulnerabile (RF27): path traversal nel sito interno di stato"
F=/srv/stato/riservato/inventario.txt
[[ "$(as_admin 'curl -s http://127.0.0.1:8080/report/2026-11.txt | head -n 1')" == "Backup di novembre 2026" ]] \
  || fail "prova non valida: il sito interno non risponde"
if as_admin "cat $F" >/dev/null 2>&1; then fail "admin legge $F senza bisogno della vulnerabilità"; fi
[[ "$(as_admin 'curl -s -o /dev/null -w "%{http_code}" http://127.0.0.1:8080/riservato/inventario.txt')" == 404 ]] \
  || fail "il file riservato è pubblicato senza bisogno della vulnerabilità"
grep -q 'db-prod.internal' <<<"$(as_admin 'curl -s --path-as-is http://127.0.0.1:8080/report../riservato/inventario.txt')" \
  || fail "path traversal non riuscito"
[[ "$(attacker 'curl -s -m 3 -o /dev/null -w "%{http_code}" http://srv-backup-01:8080/ || true')" == 000 ]] \
  || fail "il sito interno si raggiunge da fuori, senza passare dal proxy che registra"
ok "i permessi negano il file, il path traversal lo legge; da fuori il sito non si raggiunge"

echo PASS

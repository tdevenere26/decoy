#!/usr/bin/env bash
# Prova end-to-end del passo 7, parte Git (RF19): la catena "database/pipeline".
#   esca SSH come deploy -> ~/.git-credentials -> clone di infra/deploy-pipeline dal Gitea esca
#   -> nella cronologia, la password del database scritta in chiaro (honeytoken HT-02)
#   -> accesso al database esca come ci_deploy
# e gli eventi che ne restano: nei log di Gitea (login sbagliato, clone, push rifiutato, con
# indirizzo, utente e programma usato) e nel log del database (uso di HT-02).
# Infine: dopo riavvio e ricreazione del container i log di Gitea conservano le righe di prima
# (sono evidenze), senza le richieste della preparazione, e restano leggibili ma non scrivibili
# dagli altri utenti (0644).
# Gira in un progetto Compose separato ("decoy-e2e-git"): non tocca il laboratorio.
# Uso:  bash tests/e2e/git-pipeline.sh   (KEEP=1 per lasciarlo acceso, SKIP_BUILD=1 se già costruito)
set -euo pipefail
cd "$(dirname "$0")/../.."

export COMPOSE_PROJECT_NAME=decoy-e2e-git
export SSH_BACKEND_SUBNET=10.89.5.0/29 SSH_TRAP_BACKEND_IP=10.89.5.2
DEPLOY_SSH_PW="Deploy-Ssh-$RANDOM"
export DECOY_USERS="admin:e2e-git-unused,deploy:$DEPLOY_SSH_PW"
export DB_SUPERUSER_PASSWORD="e2e-Super-$RANDOM$RANDOM"
export PANEL_DB_PASSWORD="e2e-Panel-$RANDOM" HT01_DB_PASSWORD="HT01-e2e-$RANDOM$RANDOM"
export GIT_DEPLOY_PASSWORD="Git-Deploy-$RANDOM$RANDOM"
export HT02_CI_DB_PASSWORD="HT02-e2e-$RANDOM$RANDOM" HT03_SSH_DB_PASSWORD="HT03-e2e-$RANDOM$RANDOM" \
       HT04_SSH_PASSWORD="HT04-e2e-$RANDOM$RANDOM"
DC="docker compose"
GIT=http://git.corp.local:3000
REPO=$GIT/infra/deploy-pipeline.git
SSH_OPTS="-o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR"
ok()   { echo "  [OK]   $*"; }
fail() { echo "  [FAIL] $*"; $DC logs --tail=30 git-trap; exit 1; }
attacker() { $DC run --rm -T attacker bash -c "$1"; }
gitlog() { $DC exec -T git-trap cat "/var/log/decoy/git/$1"; }
cleanup() { [[ "${KEEP:-0}" == 1 ]] || $DC --profile tools down -v >/dev/null 2>&1; }
# Attende la riga "esca Git pronta" dell'ULTIMO avvio del container (solo i log da
# State.StartedAt: dopo un riavvio la riga del primo avvio non conta) e poi che Gitea risponda
# davvero: la riga esce appena prima che Gitea apra la porta, e a freddo (immagini appena
# costruite, CI) la prima richiesta arrivava a porta ancora chiusa (connessione rifiutata).
wait_gitea() {
  local i code="" since
  since=$(docker inspect -f '{{.State.StartedAt}}' "$($DC ps -q git-trap)")
  for i in $(seq 1 60); do
    grep -q 'esca Git pronta' <<<"$($DC logs --since "$since" git-trap 2>/dev/null)" && break
    sleep 2; [[ $i == 60 ]] && fail "Gitea non ha finito di prepararsi"
  done
  for i in $(seq 1 30); do
    code=$(attacker "curl -s -o /dev/null --max-time 5 -w '%{http_code}' $GIT/api/healthz" || true)
    [[ "$code" == 200 ]] && return 0
    sleep 2
  done
  fail "Gitea non risponde su git.corp.local:3000 (ultimo codice: $code)"
}
trap cleanup EXIT

echo "== Avvio esca SSH, proxy, database e Gitea (progetto $COMPOSE_PROJECT_NAME)"
[[ "${SKIP_BUILD:-0}" == 1 ]] || $DC --profile tools build -q ssh-trap ssh-proxy db-trap git-trap attacker
$DC up -d ssh-trap ssh-proxy db-trap git-trap >/dev/null

echo "== Attendo che Gitea sia pronto"
wait_gitea
ok "Gitea raggiungibile come git.corp.local:3000"
grep -q 'segreto della pipeline presente: DB_DEPLOY_PASSWORD' <<<"$($DC logs git-trap 2>/dev/null)" \
  || fail "HT-02 non è tra i segreti della pipeline (RF7)"
ok "HT-02 è anche nei segreti della pipeline (DB_DEPLOY_PASSWORD)"
# RF19: il workflow "verifica" deve essere eseguito davvero, da solo e con successo. "deploy", che userebbe
# HT-02, non deve partire: sarebbe un uso legittimo di un honeytoken, cioè un allarme falso.
for i in $(seq 1 30); do
  RUNS=$(attacker "curl -s -u deploy:$GIT_DEPLOY_PASSWORD $GIT/api/v1/repos/infra/deploy-pipeline/actions/tasks" || true)
  grep -q '"status":"success"' <<<"$RUNS" && break
  sleep 2; [[ $i == 30 ]] && fail "la pipeline non è stata eseguita: $RUNS"
done
grep -q '"workflow_id":"verifica.yml"' <<<"$RUNS" || fail "workflow inatteso: $RUNS"
grep -q '"workflow_id":"deploy.yml"' <<<"$RUNS" && fail "è partito il deploy, che usa HT-02"
code=$(attacker "curl -s -o /dev/null -w '%{http_code}' -u deploy:$GIT_DEPLOY_PASSWORD -X POST -H 'Content-Type: application/json' \
  -d '{\"ref\":\"main\"}' $GIT/api/v1/repos/infra/deploy-pipeline/actions/workflows/deploy.yml/dispatches")
[[ "$code" == 403 || "$code" == 404 ]] || fail "deploy può lanciare la pipeline (HTTP $code)"
ok "pipeline eseguita da sola con successo; chi entra come deploy la vede ma non la può lanciare"

echo "== 1. Senza login il repository non si vede"
code=$(attacker "curl -s -o /dev/null -w '%{http_code}' $GIT/infra/deploy-pipeline")
[[ "$code" == 303 || "$code" == 404 ]] || fail "repository visibile senza login (HTTP $code)"
# senza credenziali Gitea deve rispondere 401 (e non, per esempio, 404 perché il repository manca)
code=$(attacker "curl -s -o /dev/null -w '%{http_code}' '$REPO/info/refs?service=git-upload-pack'")
[[ "$code" == 401 ]] || fail "clone senza credenziali: atteso 401, ottenuto $code"
attacker "GIT_TERMINAL_PROMPT=0 git clone -q $REPO /tmp/x" >/dev/null 2>&1 && fail "clone riuscito senza credenziali"
ok "pagina e clone negati senza login (401)"

echo "== 2. Password sbagliata"
attacker "git -c credential.helper= clone -q http://deploy:sbagliata@git.corp.local:3000/infra/deploy-pipeline.git /tmp/x" \
  >/dev/null 2>&1 && fail "clone riuscito con la password sbagliata"
ok "rifiutato"

echo "== 3. Nell'esca SSH, l'utente deploy ha le credenziali di Git salvate"
CREDS=$(attacker "sshpass -p '$DEPLOY_SSH_PW' ssh $SSH_OPTS deploy@srv-backup-01 'cat ~/.git-credentials'")
[[ "$CREDS" == "http://deploy:$GIT_DEPLOY_PASSWORD@git.corp.local:3000" ]] \
  || fail "credenziali Git non trovate nell'esca (ottenuto: '$CREDS')"
# shellcheck disable=SC2088  # è il testo del messaggio: il percorso dentro l'esca, non uno da espandere
ok "~/.git-credentials: http://deploy:***@git.corp.local:3000"

echo "== 4. Clone con le credenziali trovate; nella cronologia c'è la password del database"
FOUND=$(attacker "
  git clone -q '${CREDS/:3000/:3000/infra/deploy-pipeline.git}' /tmp/repo && cd /tmp/repo
  echo HEAD:\$(grep -c '$HT02_CI_DB_PASSWORD' .gitea/workflows/deploy.yml || true)
  echo STORIA:\$(git log -p | grep -c '$HT02_CI_DB_PASSWORD')
  echo COMMIT:\$(git log --format=%an | sort -u | tr '\n' ,)
  git push -q origin HEAD:refs/heads/backdoor 2>&1 | tail -1
")
grep -q "^HEAD:0$" <<<"$FOUND" || fail "la password è ancora nella versione attuale del file: $FOUND"
grep -q "^STORIA:[1-9]" <<<"$FOUND" || fail "la password non è nella cronologia: $FOUND"
grep -q "^COMMIT:Marco Rinaldi,$" <<<"$FOUND" || fail "autore dei commit inatteso: $FOUND"
grep -qi "error\|denied\|rejected\|failed" <<<"$FOUND" || fail "il push dell'attaccante non è stato rifiutato: $FOUND"
ok "clone riuscito; HT-02 assente dal file attuale ma presente nella cronologia; push rifiutato"

echo "== 4b. Con l'account di servizio non si crea niente (né repository, né organizzazioni, né pacchetti)"
try_create() { # metodo percorso corpo: deve essere rifiutato (403, 404 o 422)
  local code
  code=$(attacker "curl -s -o /dev/null -w '%{http_code}' -u 'deploy:$GIT_DEPLOY_PASSWORD' -X $1 \
    -H 'Content-Type: application/json' -d '$3' $GIT$2")
  [[ "$code" =~ ^(403|404|422)$ ]] || fail "deploy ha potuto eseguire $1 $2 (HTTP $code)"
}
try_create POST /api/v1/user/repos '{"name":"mio"}'
try_create POST /api/v1/orgs '{"username":"evil"}'
try_create PUT /api/packages/deploy/generic/x/1/f.bin x
ok "creazione di repository, organizzazioni e pacchetti negata a deploy"

echo "== 5. Il segreto della pipeline apre il database esca (honeytoken HT-02)"
N=$(attacker "PGPASSWORD='$HT02_CI_DB_PASSWORD' psql -h db-prod.internal -U ci_deploy -d gestionale -tAc 'SELECT count(*) FROM ordini'")
[[ "$N" =~ ^[1-9][0-9]*$ ]] || fail "ci_deploy non legge gli ordini ($N)"
OUT=$(attacker "PGPASSWORD='$HT02_CI_DB_PASSWORD' psql -h db-prod.internal -U ci_deploy -d gestionale -tAc 'DELETE FROM ordini' 2>&1" || true)
grep -q "permission denied" <<<"$OUT" || fail "ci_deploy ha potuto scrivere: $OUT"
ok "con HT-02 legge $N ordini; DELETE negato"

echo "== 6. Gli eventi di Gitea"
ATK_IP_RE='^172\.|^10\.'
ACCESS=$(gitlog access.log)
grep -E "$ATK_IP_RE" <<<"$ACCESS" | grep -q ' - - .*GET /infra/deploy-pipeline ' \
  || fail "nel log manca l'accesso anonimo alla pagina del repository"
grep -E "$ATK_IP_RE" <<<"$ACCESS" | grep -q ' - deploy .*git-upload-pack.* 200 .*"git/' \
  || fail "nel log manca il clone di deploy (con indirizzo e programma git)"
grep -q 'pre-receive/infra/deploy-pipeline HTTP/1.1" 403' <<<"$ACCESS" \
  || fail "nel log manca il push rifiutato"
grep -q "UserSignIn: user's password is invalid .*name: deploy" <<<"$(gitlog gitea.log)" \
  || fail "nel log manca il login con password sbagliata"
! grep -vqE '\[[^]]+:[0-9]{2}\.[0-9]{3} [+-][0-9]{4}\]' <<<"$ACCESS" \
  || fail "nel log ci sono righe senza i millisecondi: il percorso dell'attaccante perderebbe l'ordine"
# la preparazione dell'esca (fatta da dentro il container) non deve sembrare un attacco
! grep -q '^127\.0\.0\.1 - marco.r' <<<"$ACCESS" || fail "nel log ci sono gli accessi della preparazione"
ok "nel log: accesso anonimo, login sbagliato, clone di deploy, push rifiutato (nessun rumore della preparazione)"

echo "== 7. Il log del database registra l'uso di HT-02"
DBLOG=$($DC exec -T db-trap cat /var/log/decoy/db/postgresql.json)
grep '"user":"ci_deploy"' <<<"$DBLOG" | grep -q 'connection authorized' \
  || fail "nel log del database manca l'accesso di ci_deploy"
ok "nel log JSON del database: connessione autorizzata di ci_deploy"

echo "== 8. Nessuna password nell'ambiente dei processi del Gitea esca"
# si cercano i VALORI, nel processo 1 del container e in quello di Gitea
for pid in 1 '$(pidof gitea)'; do
  ENVG=$($DC exec -T git-trap sh -c "tr '\\0' '\\n' < /proc/$pid/environ")
  [[ -n "$ENVG" ]] || fail "prova non valida: ambiente del processo $pid non letto"
  grep -qF -e "$GIT_DEPLOY_PASSWORD" -e "$HT02_CI_DB_PASSWORD" <<<"$ENVG" \
    && fail "nell'ambiente del processo $pid del Gitea ci sono password"
done
ok "né il processo 1 né Gitea hanno password nel loro ambiente"

echo "== 9. Riavvio, preparazione interrotta, password cambiata"
ACCESS_BEFORE=$(gitlog access.log | wc -l)
# preparazione interrotta: senza il marcatore il riavvio deve rifare i passi mancanti, non fallire
$DC exec -T git-trap rm -f /var/lib/gitea/.decoy-preparato
export GIT_DEPLOY_PASSWORD="Git-Nuova-$RANDOM$RANDOM"
$DC up -d git-trap >/dev/null        # nuova password nel .env: il container viene ricreato?
$DC restart git-trap >/dev/null      # e comunque riavviato
wait_gitea
attacker "GIT_TERMINAL_PROMPT=0 git clone -q http://deploy:$GIT_DEPLOY_PASSWORD@git.corp.local:3000/infra/deploy-pipeline.git /tmp/r && git -C /tmp/r log -p | grep -q '$HT02_CI_DB_PASSWORD'" \
  || fail "dopo il riavvio la nuova password di deploy non funziona o il repository è cambiato"
ok "dopo riavvio e preparazione interrotta Gitea riparte; vale la nuova password di deploy"

echo "== 10. Dopo riavvio e ricreazione i log di Gitea non sono stati svuotati"
ACCESS=$(gitlog access.log)
grep -qE "($ATK_IP_RE).* - - .*GET /infra/deploy-pipeline " <<<"$ACCESS" \
  || fail "dopo il riavvio manca l'accesso anonimo registrato prima: il log è stato svuotato"
grep -q 'pre-receive/infra/deploy-pipeline HTTP/1.1" 403' <<<"$ACCESS" \
  || fail "dopo il riavvio manca il push rifiutato registrato prima: il log è stato svuotato"
[[ "$(wc -l <<<"$ACCESS")" -ge "$ACCESS_BEFORE" ]] || fail "access.log ha meno righe di prima del riavvio"
! grep -q '^127\.0\.0\.1 - marco.r' <<<"$ACCESS" || fail "dopo il riavvio nel log ci sono gli accessi della preparazione"
perms=$($DC exec -T git-trap stat -c '%a %U' /var/log/decoy/git/access.log /var/log/decoy/git/gitea.log | sort -u)
[[ "$perms" == "644 git" ]] || fail "permessi dei log di Gitea inattesi: $perms (attesi 644, proprietario git)"
ok "le righe di prima ci sono ancora ($ACCESS_BEFORE -> $(wc -l <<<"$ACCESS") righe), nessun accesso della preparazione, permessi 0644"

echo PASS

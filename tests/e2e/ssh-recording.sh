#!/usr/bin/env bash
# Prova end-to-end del passo 2 (RF31): la registrazione sopravvive alla cancellazione
# della history e a un root dentro l'esca; l'esca non si raggiunge senza il proxy.
#
# Gira in un progetto Compose SEPARATO ("decoy-e2e", con volumi e reti propri): non tocca
# l'ambiente di laboratorio né le sue registrazioni.
# Uso:  bash tests/e2e/ssh-recording.sh   (KEEP=1 per lasciarlo acceso, SKIP_BUILD=1 se le
#       immagini sono già costruite)
set -euo pipefail
cd "$(dirname "$0")/../.."

export COMPOSE_PROJECT_NAME=decoy-e2e
export SSH_BACKEND_SUBNET=10.89.1.0/29 SSH_TRAP_BACKEND_IP=10.89.1.2   # diverse dal laboratorio
export DECOY_USERS="admin:Prova-E2E-2026,deploy:d3pl0y-n1ght"
# variabili richieste da altri servizi del Compose (qui non usati, ma Compose le controlla tutte)
export DB_SUPERUSER_PASSWORD=e2e-super PANEL_DB_PASSWORD=e2e-panel HT01_DB_PASSWORD=e2e-ht01
export GIT_DEPLOY_PASSWORD=e2e-git-deploy HT02_CI_DB_PASSWORD=e2e-ht02-ci HT03_SSH_DB_PASSWORD=e2e-ht03-ssh \
       HT04_SSH_PASSWORD=e2e-ht04-svc
PASS="Prova-E2E-2026"
MARK="MARK$RANDOM$RANDOM"
CTRL="CTRL$RANDOM$RANDOM"           # marcatore del controllo 3a, indipendente da MARK
SSH_OPTS="-o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR"
HOST=srv-backup-01                  # per l'attaccante, il proxy È il server
DC="docker compose"
ok()   { echo "  [OK]   $*"; }
fail() { echo "  [FAIL] $*"; $DC logs --tail=30 ssh-proxy ssh-trap; exit 1; }
attacker() { $DC run --rm -T attacker "$@"; }

cleanup() { [[ "${KEEP:-0}" == 1 ]] || $DC --profile tools down -v >/dev/null 2>&1; }
trap cleanup EXIT

echo "== Avvio esca e proxy (progetto $COMPOSE_PROJECT_NAME)"
[[ "${SKIP_BUILD:-0}" == 1 ]] || $DC --profile tools build -q
$DC up -d ssh-trap ssh-proxy mgmt-canary >/dev/null

echo "== Attendo che il proxy risponda"
for i in $(seq 1 30); do
  if attacker bash -c "exec 3<>/dev/tcp/$HOST/22" 2>/dev/null; then break; fi
  sleep 1; [[ $i == 30 ]] && fail "il proxy non risponde su $HOST:22"
done
ok "proxy raggiungibile da decoy-net come $HOST:22"

echo "== 0. L'esca NON si raggiunge direttamente (solo attraverso il proxy)"
if attacker bash -c "timeout 3 bash -c 'exec 3<>/dev/tcp/ssh-trap/22'" 2>/dev/null; then
  fail "ssh-trap:22 raggiungibile da decoy-net: si entrerebbe senza registrazione"
fi
ok "ssh-trap:22 chiusa per l'attaccante"

echo "== 1. Il banner del proxy è uguale a quello dell'esca"
B_TRAP=$($DC exec -T ssh-proxy bash -c "exec 3<>/dev/tcp/trap-backend/22; head -n1 <&3" | tr -d '\r')
B_PROXY=$(attacker bash -c "exec 3<>/dev/tcp/$HOST/22; head -n1 <&3" | tr -d '\r')
[[ -n "$B_TRAP" && "$B_TRAP" == "$B_PROXY" ]] \
  || fail "banner diversi: esca='$B_TRAP' proxy='$B_PROXY' (aggiorna SERVER_IDENTIFICATION)"
ok "banner: $B_PROXY"

echo "== 2. Password sbagliata: login rifiutato"
if attacker sshpass -p sbagliata ssh $SSH_OPTS admin@$HOST true 2>/dev/null; then
  fail "login riuscito con password sbagliata"
fi
ok "rifiutato"

echo "== 3a. Controllo: senza cancellazione la history dell'esca registra i comandi"
attacker sshpass -p "$PASS" ssh -tt $SSH_OPTS admin@$HOST >/dev/null 2>&1 <<CMDS || true
echo $CTRL
exit
CMDS
sleep 1
$DC exec -T ssh-trap grep -qs "$CTRL" /home/admin/.bash_history \
  || fail "la history dell'esca non registra nulla: il punto 4 non proverebbe niente"
ok "la history dell'esca funziona (serve a rendere valido il punto 4)"

echo "== 3b. Sessione interattiva con cancellazione della history"
attacker sshpass -p "$PASS" ssh -tt $SSH_OPTS admin@$HOST >/dev/null 2>&1 <<CMDS || true
echo $MARK
whoami
cat notes.txt
rm -f ~/.bash_history
history -c
exit
CMDS
sleep 1

echo "== 4. Dentro l'esca non resta traccia"
if $DC exec -T ssh-trap grep -qs -e "$MARK" -e "$CTRL" /home/admin/.bash_history; then
  fail "la history dell'esca contiene ancora i comandi: la prova non è valida"
fi
ok "history dell'esca cancellata dall'attaccante"

echo "== 5. La registrazione del proxy contiene tutto"
CASTS=$($DC exec -T ssh-proxy sh -c "grep -l -- '$MARK' /recordings/*.cast" || true)
[[ $(echo "$CASTS" | grep -c .) == 1 ]] || fail "attesa 1 registrazione con $MARK, trovate: $CASTS"
CAST=$(echo "$CASTS" | tr -d '\r')
for needle in "$MARK" whoami "rm -f ~/.bash_history" "history -c" "ruotare le credenziali"; do
  $DC exec -T ssh-proxy grep -qF -- "$needle" "$CAST" || fail "manca '$needle' in $CAST"
done
ok "registrazione $(basename "$CAST") con input, output e cancellazione"

echo "== 6. Un root nell'esca non trova né altera la registrazione"
H1=$($DC exec -T ssh-proxy sha256sum "$CAST" | cut -d' ' -f1)
$DC exec -T -u root ssh-trap bash -c '
  test ! -e /recordings || exit 10
  [ -z "$(find / -xdev \( -name "*.cast" -o -name events.jsonl \) 2>/dev/null)" ] || exit 11
  pgrep -x java >/dev/null && exit 12
  test ! -e /var/log/decoy/ssh || exit 13
  ! grep -qE " /(recordings|var/log/decoy/ssh) " /proc/mounts || exit 14
  rm -rf /home/admin /var/log/* ; pkill -9 -u admin || true' \
  || fail "il root nell'esca vede i volumi del proxy (registrazioni o eventi), i file .cast o il processo del proxy (codice $?)"
H2=$($DC exec -T ssh-proxy sha256sum "$CAST" | cut -d' ' -f1)
[[ "$H1" == "$H2" ]] || fail "la registrazione è cambiata dopo le azioni del root"
ok "root nell'esca: nessun accesso ai volumi delle registrazioni e degli eventi, al processo o ai file; sha256 invariato"

echo "== 7. Il comando exec viene registrato con il suo codice d'uscita"
# si usa "deploy": la home di admin è stata cancellata dal root al punto 6
set +e; attacker sshpass -p "d3pl0y-n1ght" ssh $SSH_OPTS deploy@$HOST "id; exit 7" >/dev/null 2>&1; rc=$?; set -e
[[ $rc == 7 ]] || fail "codice d'uscita atteso 7, ottenuto $rc"
$DC exec -T ssh-proxy sh -c "grep -l '\"command\":\"id; exit 7\"' /recordings/*.cast" >/dev/null \
  || fail "registrazione del comando exec non trovata"
ok "exec inoltrato (exit 7) e registrato"

echo "== 8. Le credenziali vere non arrivano sul disco del proxy, gli honeytoken sì (RS17)"
# in un terminale: la password passa due volte, come tasti digitati e come eco
attacker sshpass -p "d3pl0y-n1ght" ssh -tt $SSH_OPTS deploy@$HOST >/dev/null 2>&1 <<'CMDS' || true
PGPASSWORD=Vera-8841 true
echo fine-prova-8841
exit
CMDS
attacker sshpass -p "d3pl0y-n1ght" ssh $SSH_OPTS deploy@$HOST \
  "echo ADMIN_PASSWORD=Vera-8842; echo DB_PASSWORD=$HT03_SSH_DB_PASSWORD" >/dev/null 2>&1
sleep 1
for f in '/recordings/*.cast' /var/log/decoy/ssh/events.jsonl; do
  TEXT=$($DC exec -T ssh-proxy sh -c "cat $f")
  for needle in fine-prova-8841 'PGPASSWORD=[nascosto] true' 'ADMIN_PASSWORD=[nascosto]' "DB_PASSWORD=$HT03_SSH_DB_PASSWORD"; do
    grep -qF -- "$needle" <<<"$TEXT" || fail "manca '$needle' in $f"
  done
  if grep -qE 'Vera-884[12]' <<<"$TEXT"; then fail "una password vera è finita in $f"; fi
done
ok "password nascoste in registrazioni ed eventi; HT-03 leggibile"

echo "PASS"

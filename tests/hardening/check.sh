#!/usr/bin/env bash
# Prova di hardening e ripristino delle esche (passo 9; requisiti RS7, RS12-RS14).
#
#  1. Privilegi: ogni container gira con cap_drop ALL (più solo le capability elencate qui sotto),
#     no-new-privileges, senza --privileged, senza socket Docker né cartelle dell'host montate.
#  2. Risorse: ogni container ha limiti di CPU, RAM e processi; una "fork bomb" lanciata da un
#     utente dentro l'esca SSH si ferma al limite e il proxy continua a funzionare.
#  3. Ripristino: dopo scripts/reset-esche.sh i file e i processi lasciati dall'attaccante non
#     ci sono più, mentre le evidenze (registrazioni, eventi, log) restano.
#
# Gira in un progetto Compose SEPARATO ("decoy-hard", con volumi e reti propri): non tocca
# l'ambiente di laboratorio.
# Uso:  bash tests/hardening/check.sh   (KEEP=1 per lasciarlo acceso, SKIP_BUILD=1 se le
#       immagini sono già costruite)
set -euo pipefail
cd "$(dirname "$0")/../.."

export COMPOSE_PROJECT_NAME=decoy-hard
export SSH_BACKEND_SUBNET=10.89.3.0/29 SSH_TRAP_BACKEND_IP=10.89.3.2   # diverse dal laboratorio
export DECOY_USERS="admin:Prova-Hard-2026"
export DB_SUPERUSER_PASSWORD=hard-super PANEL_DB_PASSWORD=hard-panel HT01_DB_PASSWORD=hard-ht01
export GIT_DEPLOY_PASSWORD=e2e-git-deploy HT02_CI_DB_PASSWORD=e2e-ht02-ci HT03_SSH_DB_PASSWORD=hard-ht03-ssh \
       HT04_SSH_PASSWORD=hard-ht04-svc
# Le esche e il proxy: sono i servizi che questa prova avvia e su cui fa le prove dal vivo.
TRAPS=(ssh-trap ssh-proxy db-trap web-panel git-trap mgmt-canary)
DC="docker compose"
ok()   { echo "  [OK]   $*"; }
fail() { echo "  [FAIL] $*"; exit 1; }
cid()  { $DC ps -q "$1"; }
insp() { docker inspect -f "$2" "$(cid "$1")"; }

# Capability ammesse per ogni servizio, oltre a "nessuna" (cap_drop: ALL). Ogni voce va
# giustificata in docker-compose.yml: chi ne aggiunge una deve aggiornare anche questa tabella.
# Un servizio che non compare qui (per esempio uno aggiunto da una compagna) non ne può avere.
# (una funzione e non un array associativo: il bash del Mac è il 3.2, che non li conosce)
allowed_caps() {
  case $1 in
    ssh-trap) echo "AUDIT_WRITE CHOWN DAC_OVERRIDE FOWNER SETGID SETUID SYS_CHROOT" ;;
    db-trap)  echo "CHOWN DAC_OVERRIDE FOWNER SETGID SETUID" ;;
    *)        echo "" ;;
  esac
}

# Login come lo fa un attaccante: shell INTERATTIVA (con terminale, -tt). Un login senza
# terminale funziona anche con meno privilegi e non basterebbe a provare che l'esca è usabile.
# Fino a 5 tentativi: subito dopo l'avvio il proxy risponde già mentre sshd nell'esca sta ancora
# partendo.
ssh_login_ok() {
  local i
  for i in 1 2 3 4 5; do
    $DC run --rm -T attacker bash -c "printf 'echo LOGIN-OK-\$((6*7))\nexit\n' | sshpass -p Prova-Hard-2026 \
      ssh -tt -o StrictHostKeyChecking=no -o UserKnownHostsFile=/dev/null -o LogLevel=ERROR \
      admin@srv-backup-01" 2>/dev/null | grep -q LOGIN-OK-42 && return 0
    sleep 3
  done
  return 1
}

cleanup() { [[ "${KEEP:-0}" == 1 ]] || $DC --profile tools down -v >/dev/null 2>&1; }
trap cleanup EXIT

echo "== Avvio delle esche (progetto $COMPOSE_PROJECT_NAME)"
[[ "${SKIP_BUILD:-0}" == 1 ]] || $DC --profile tools build -q
$DC up -d "${TRAPS[@]}" >/dev/null
for i in $(seq 1 30); do
  $DC run --rm -T attacker bash -c "exec 3<>/dev/tcp/srv-backup-01/22" 2>/dev/null && break
  sleep 2; [[ $i == 30 ]] && fail "il proxy non risponde"
done
ssh_login_ok || fail "con i privilegi ridotti il login SSH interattivo non funziona"
ok "esche avviate; login SSH interattivo riuscito con i privilegi ridotti"

echo "== 1. Privilegi minimi"
# I controlli sulla configurazione valgono per TUTTI i servizi del docker-compose.yml, compresi
# quelli delle compagne (per esempio l'orchestratore di Roberta) e quelli che partono solo a
# richiesta: si leggono dalla configurazione con "docker compose config", senza avviarli.
python3 -c pass 2>/dev/null || fail "serve python3 (sul Mac: xcode-select --install)"
ALL=$($DC --profile tools config --services)
CFG=$($DC --profile tools config --format json)
cfg() { echo "$CFG" | python3 -c "import json,sys; s=json.load(sys.stdin)['services']['$1']; print($2)"; }
for s in $ALL; do
  [[ "$(cfg "$s" "s.get('privileged', False)")" == False ]] || fail "$s è privileged"
  [[ "$(cfg "$s" "' '.join(s.get('cap_drop', []))")" == *ALL* ]] || fail "$s non ha cap_drop: ALL"
  for c in $(cfg "$s" "' '.join(s.get('cap_add', []))"); do
    c=${c#CAP_}
    [[ " $(allowed_caps "$s") " == *" $c "* ]] || fail "$s aggiunge la capability $c, non ammessa"
  done
  [[ "$(cfg "$s" "' '.join(s.get('security_opt', []))")" == *no-new-privileges* ]] \
    || fail "$s senza no-new-privileges"
  # solo volumi Docker con nome: nessuna cartella dell'host e nessun socket Docker
  binds=$(cfg "$s" "' '.join(v['source'] for v in s.get('volumes', []) if v.get('type') == 'bind')")
  [[ -z "$binds" ]] || fail "$s monta cartelle dell'host: $binds"
  [[ "$(cfg "$s" "s.get('cpus', 0) and s.get('mem_limit', 0) and s.get('pids_limit', 0) and 1 or 0")" == 1 ]] \
    || fail "$s senza limiti di CPU, RAM o processi"
done
ok "tutti i servizi ($(echo $ALL | wc -w)): cap_drop ALL, no-new-privileges, nessuna cartella dell'host, limiti"

# Poi la configurazione EFFETTIVA dei container avviati (non solo quella scritta nel file)
for s in "${TRAPS[@]}"; do
  [[ "$(insp "$s" '{{.HostConfig.Privileged}}')" == false ]] || fail "$s è privileged"
  drop=$(insp "$s" '{{join .HostConfig.CapDrop " "}}')
  [[ " $drop " == *" ALL "* ]] || fail "$s non ha cap_drop: ALL (ha: '$drop')"
  for c in $(insp "$s" '{{join .HostConfig.CapAdd " "}}'); do
    c=${c#CAP_}
    [[ " $(allowed_caps "$s") " == *" $c "* ]] || fail "$s aggiunge la capability $c, non ammessa"
  done
  sec=$(insp "$s" '{{join .HostConfig.SecurityOpt " "}}')
  [[ "$sec" == *no-new-privileges* ]] || fail "$s senza no-new-privileges (ha: '$sec')"
  # solo volumi Docker con nome: nessuna cartella dell'host e nessun socket Docker
  mounts=$(insp "$s" '{{range .Mounts}}{{.Type}}:{{.Source}} {{end}}')
  [[ "$mounts" != *bind:* ]] || fail "$s monta una cartella dell'host: $mounts"
  [[ "$mounts" != *docker.sock* ]] || fail "$s monta il socket Docker"
done
ok "cap_drop ALL, solo le capability ammesse, no-new-privileges, nessuna cartella dell'host"

# Prova dal vivo, non solo la configurazione: il processo principale dell'esca SSH non deve poter
# acquisire privilegi nuovi, e il pannello (che non ne aggiunge) non deve averne nessuno.
[[ "$($DC exec -T ssh-trap grep NoNewPrivs /proc/1/status | tr -d '[:space:]')" == NoNewPrivs:1 ]] \
  || fail "nell'esca SSH no-new-privileges non è attivo"
for s in web-panel git-trap; do
  [[ "$($DC exec -T $s grep CapEff /proc/1/status | awk '{print $2}')" == 0000000000000000 ]] \
    || fail "$s ha ancora delle capability effettive"
done
ok "nell'esca SSH NoNewPrivs=1; pannello e Gitea non hanno capability effettive"
# RS12: il processo principale di pannello, Gitea e database non è root. L'esca SSH è l'eccezione
# dichiarata in tests/isolation/README.md: sshd deve poter diventare l'utente che fa login.
for s in web-panel git-trap db-trap; do
  uid=$($DC exec -T "$s" awk '/^Uid/ {print $3}' /proc/1/status | tr -d '[:space:]')
  [[ "$uid" =~ ^[1-9][0-9]*$ ]] || fail "$s: il processo principale gira come root (uid '$uid')"
done
ok "pannello, Gitea e database esca girano come utenti non root"

# RS12, visto dal computer: con quale utente dell'HOST girano i processi. Si può leggere solo su Linux; con
# Docker Desktop i container stanno in una macchina virtuale e i loro processi sull'host non esistono.
# REQUIRE_USERNS=1 (nella CI) pretende la rimappatura degli utenti: anche il root di sshd deve
# essere un utente qualunque dell'host. Senza, l'esca SSH è il limite dichiarato nel README.
if [[ "$(uname -s)" == Linux ]]; then
  for s in "${TRAPS[@]}"; do
    uid=$(awk '/^Uid/ {print $3}' "/proc/$(insp "$s" '{{.State.Pid}}')/status" 2>/dev/null || true)
    [[ "$uid" =~ ^[0-9]+$ ]] || fail "prova non valida: utente dell'host di $s non letto"
    if [[ "$uid" == 0 ]]; then
      [[ "${REQUIRE_USERNS:-0}" != 1 && "$s" == ssh-trap ]] || fail "$s gira come root anche sull'host (RS12)"
      echo "  [LIMITE] $s è root anche sull'host: serve userns-remap o Docker rootless (tests/isolation/README.md)"
    elif [[ "${REQUIRE_USERNS:-0}" == 1 && "$uid" -lt 100000 ]]; then
      fail "$s: uid $uid sull'host, gli utenti non sono rimappati"
    fi
  done
  [[ "${REQUIRE_USERNS:-0}" != 1 ]] || ok "utenti rimappati: nessun processo delle esche è root sull'host, nemmeno sshd"
elif [[ "${REQUIRE_USERNS:-0}" == 1 ]]; then
  fail "REQUIRE_USERNS si può provare solo su Linux"
fi

echo "== 1b. Nessuna password o honeytoken nelle immagini"
# Le password arrivano all'avvio (variabili d'ambiente), mai al momento della costruzione: nelle
# immagini non deve esserci nessuno dei valori usati qui né di quelli di .env.example. Si cerca
# nel file system di ogni immagine com'è stata costruita (docker export: tar non compresso) e
# nella sua configurazione (variabili e cronologia della costruzione).
SECRETS=("${DECOY_USERS#*:}" "$DB_SUPERUSER_PASSWORD" "$PANEL_DB_PASSWORD" "$HT01_DB_PASSWORD" \
         "$GIT_DEPLOY_PASSWORD" "$HT02_CI_DB_PASSWORD" "$HT03_SSH_DB_PASSWORD" "$HT04_SSH_PASSWORD")
while IFS= read -r line; do
  [[ "$line" =~ ^[A-Z0-9_]*PASSWORD[A-Z0-9_]*=(.+)$ ]] && SECRETS+=("${BASH_REMATCH[1]}")
  [[ "$line" =~ ^DECOY_USERS=(.+)$ ]] && for e in ${BASH_REMATCH[1]//,/ }; do SECRETS+=("${e#*:}"); done
  [[ "$line" =~ ^COLLECTOR_TOKEN_[A-Z]+=(.+)$ ]] && SECRETS+=("${BASH_REMATCH[1]}")
done < .env.example
GREP_ARGS=(); for v in "${SECRETS[@]}"; do [[ ${#v} -ge 6 ]] && GREP_ARGS+=(-e "$v"); done
[[ ${#GREP_ARGS[@]} -ge 36 ]] || fail "prova non valida: troppo pochi valori da cercare (${#GREP_ARGS[@]})"
IMAGES=(decoy/ssh-trap decoy/ssh-proxy decoy/db-trap decoy/web-panel decoy/git-trap decoy/collector decoy/events-db decoy/log-shipper)
for img in "${IMAGES[@]}"; do
  c=$(docker create "$img")
  # controllo positivo: in ogni immagine Linux c'è la riga di root in /etc/passwd
  base=$(docker export "$c" | grep -a -c -F 'root:x:0:0:' || true)
  hits=$(docker export "$c" | grep -a -F -o "${GREP_ARGS[@]}" | sort -u || true)
  docker rm "$c" >/dev/null
  [[ "$base" -ge 1 ]] || fail "prova non valida: nel file system di $img non si legge nulla"
  [[ -z "$hits" ]] || fail "nel file system di $img c'è un segreto: $(head -c 12 <<<"$hits")…"
  cfg=$(docker image inspect -f '{{json .Config.Env}}' "$img"; docker history --no-trunc --format '{{.CreatedBy}}' "$img")
  hits=$(grep -F -o "${GREP_ARGS[@]}" <<<"$cfg" | sort -u || true)
  [[ -z "$hits" ]] || fail "nella configurazione di $img c'è un segreto: $(head -c 12 <<<"$hits")…"
done
ok "${#IMAGES[@]} immagini: nessuna delle $(( ${#GREP_ARGS[@]} / 2 )) password, honeytoken e token del collettore nel file system né nella configurazione"

echo "== 2. Limiti di risorse"
for s in "${TRAPS[@]}"; do
  read -r cpu mem pids <<<"$(insp "$s" '{{.HostConfig.NanoCpus}} {{.HostConfig.Memory}} {{.HostConfig.PidsLimit}}')"
  [[ "$cpu" -gt 0 && "$mem" -gt 0 && "${pids:-0}" -gt 0 ]] \
    || fail "$s senza limiti di CPU/RAM/processi ($cpu $mem $pids)"
done
ok "tutti i servizi hanno limiti di CPU, RAM e processi"

LIMIT=$(insp ssh-trap '{{.HostConfig.PidsLimit}}')
# "fork bomb" controllata: l'utente dell'esca prova ad avviare il doppio dei processi ammessi.
# Si usa sh (dash), che al primo fork fallito si ferma: bash ritenterebbe per decine di secondi.
# I processi durano 20 s, così l'esca torna libera da sola.
OUT=$($DC exec -T -u admin -e N=$((LIMIT * 2)) ssh-trap \
  sh -c 'i=0; while [ $i -lt $N ]; do sleep 20 & i=$((i+1)); done' 2>&1 || true)
# contati da FUORI: dentro l'esca, al limite, non si può avviare nemmeno "ps"
N=$(docker stats --no-stream --format '{{.PIDs}}' "$(cid ssh-trap)")
echo "$OUT" | grep -qiE "cannot fork|resource temporarily unavailable" \
  || fail "la fork bomb non ha trovato il limite: $(echo "$OUT" | tail -2)"
# al limite, ma non oltre: così è pids_limit a fermarla, non un altro limite più basso
[[ "$N" -le "$LIMIT" && "$N" -ge $((LIMIT - 10)) ]] || fail "nell'esca girano $N processi (limite $LIMIT)"
$DC run --rm -T attacker bash -c "exec 3<>/dev/tcp/srv-backup-01/22" 2>/dev/null \
  || fail "durante la fork bomb il proxy non risponde più"
ok "fork bomb fermata a $N processi (limite $LIMIT); il proxy risponde ancora"
sleep 25   # i processi della fork bomb terminano da soli

# disco: scrivere 200 MB in /tmp deve fermarsi al limite, non riempire il disco del computer
OUT=$($DC exec -T -u admin ssh-trap sh -c 'dd if=/dev/zero of=/tmp/riempi bs=1M count=200 2>&1; rm -f /tmp/riempi' || true)
echo "$OUT" | grep -qi "no space left" || fail "in /tmp dell'esca si scrivono 200 MB senza limite: $OUT"
ok "scrittura di 200 MB in /tmp fermata dal limite di spazio"

echo "== 3. Ripristino dopo una catena d'attacco"
# l'attaccante lascia un file, un processo in background e una riga nel database degli eventi
$DC exec -T -u admin ssh-trap bash -c 'echo traccia > /tmp/lasciato; echo traccia > ~/lasciato; nohup sleep 9999 >/dev/null 2>&1 &'
$DC exec -T web-panel sh -c 'echo "{\"prova\":\"evidenza\"}" >> /var/log/decoy/web/events.jsonl'
DB_VOL_BEFORE=$(insp db-trap '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql/data"}}{{.Name}}{{end}}{{end}}')
GIT_VOL_BEFORE=$(insp git-trap '{{range .Mounts}}{{if eq .Destination "/var/lib/gitea"}}{{.Name}}{{end}}{{end}}')
[[ -n "$GIT_VOL_BEFORE" ]] || fail "prova non valida: non trovo il volume dati di Gitea"
[[ -n "$DB_VOL_BEFORE" ]] || fail "prova non valida: non trovo il volume dati del database"

n_evid() { { find evidenze -mindepth 1 -maxdepth 1 -type d -name "*-$COMPOSE_PROJECT_NAME" 2>/dev/null || true; } | wc -l | tr -d ' '; }
EVID_BEFORE=$(n_evid)
bash scripts/reset-esche.sh >/dev/null

$DC exec -T ssh-trap bash -c 'test ! -e /tmp/lasciato && test ! -e /home/admin/lasciato' \
  || fail "i file lasciati dall'attaccante sono ancora nell'esca SSH"
! $DC exec -T ssh-trap pgrep -u admin sleep >/dev/null || fail "il processo dell'attaccante gira ancora"
DB_VOL_AFTER=$(insp db-trap '{{range .Mounts}}{{if eq .Destination "/var/lib/postgresql/data"}}{{.Name}}{{end}}{{end}}')
[[ "$DB_VOL_AFTER" != "$DB_VOL_BEFORE" ]] || fail "il database esca non è stato ricreato da zero"
$DC exec -T web-panel grep -q '"prova":"evidenza"' /var/log/decoy/web/events.jsonl \
  || fail "il ripristino ha cancellato gli eventi (evidenze)"
# il vecchio volume dei dati del database va cancellato, non solo staccato: altrimenti resta
# sul disco con i dati della catena precedente
! docker volume inspect "$DB_VOL_BEFORE" >/dev/null 2>&1 || fail "il vecchio volume del database esiste ancora"
! docker volume inspect "$GIT_VOL_BEFORE" >/dev/null 2>&1 || fail "il vecchio volume dati di Gitea esiste ancora"
ok "file, processi e dati di database e Gitea azzerati (vecchi volumi cancellati); eventi conservati"

# prima di cancellare, il reset salva i reperti: log dei container e file lasciati dall'attaccante
# (solo le cartelle di questo progetto: un ripristino del laboratorio nello stesso momento
# creerebbe la sua, che non va né controllata né cancellata)
EVID=$(ls -td evidenze/*-"$COMPOSE_PROJECT_NAME"/ 2>/dev/null | head -1 || true)
[[ $(n_evid) -gt $EVID_BEFORE && -n "$EVID" ]] || fail "il reset non ha salvato le evidenze"
grep -q "Accepted password for admin" "$EVID/ssh-trap.log" || fail "nelle evidenze mancano i log dell'esca SSH"
# (l'elenco prima in una variabile: con "tar | grep -q" e pipefail, grep chiude la pipe appena
# trova la riga, tar muore di SIGPIPE e la riga risulterebbe "fallita" a caso)
LISTA=$(tar -tf "$EVID/ssh-trap-file.tar")
grep -q "home/admin/lasciato" <<<"$LISTA" || fail "nelle evidenze manca il file lasciato dall'attaccante"
ok "evidenze salvate in $EVID: log dei container e file dell'attaccante"
rm -rf "$EVID"

# l'esca ripristinata deve funzionare di nuovo (login SSH con la password di partenza)
for i in $(seq 1 30); do
  $DC run --rm -T attacker bash -c "exec 3<>/dev/tcp/srv-backup-01/22" 2>/dev/null && break
  sleep 2; [[ $i == 30 ]] && fail "dopo il ripristino il proxy non risponde"
done
ssh_login_ok || fail "dopo il ripristino il login SSH non funziona"
ok "dopo il ripristino l'esca SSH accetta di nuovo il login"

# un'esca caduta durante la catena (qui: uccisa) va ripristinata; una mai avviata (qui: il
# pannello, rimosso) resta spenta: una catena che usa solo l'esca SSH non deve accendere le altre
GIT_CID_BEFORE=$(cid git-trap)
docker kill "$GIT_CID_BEFORE" >/dev/null
$DC rm -sf web-panel >/dev/null 2>&1
bash scripts/reset-esche.sh >/dev/null
[[ -n "$(cid git-trap)" && "$(cid git-trap)" != "$GIT_CID_BEFORE" ]] \
  || fail "il ripristino non ha ricreato l'esca caduta (git-trap)"
[[ -z "$($DC ps -aq web-panel)" ]] || fail "il ripristino ha avviato un'esca che non c'era (web-panel)"
EVID=$(ls -td evidenze/*-"$COMPOSE_PROJECT_NAME"/ 2>/dev/null | head -1 || true)
[[ -n "$EVID" && -e "$EVID/git-trap.log" && ! -e "$EVID/web-panel.log" ]] \
  || fail "il ripristino non ha agito sulle esche giuste ($EVID)"
rm -rf "$EVID"
$DC up -d web-panel >/dev/null
ok "l'esca caduta viene ricreata, quella mai avviata resta spenta"

echo "== 4. Riavvio (per esempio dopo che il Mac si è spento)"
# con meno privilegi alcuni programmi partono la prima volta ma non al riavvio, quando i loro
# file esistono già: PostgreSQL, per esempio, non legge più la propria cartella dati
$DC restart ssh-trap db-trap >/dev/null
for i in $(seq 1 30); do
  $DC run --rm -T attacker bash -c "PGPASSWORD=hard-ht01 psql -h db-prod.internal -U backup \
    -d gestionale -tAc 'select count(*) from clienti'" 2>/dev/null | grep -q '^12$' && break
  sleep 2; [[ $i == 30 ]] && fail "dopo il riavvio il database esca non risponde"
done
ssh_login_ok || fail "dopo il riavvio il login SSH non funziona"
ok "dopo il riavvio il database esca risponde e l'esca SSH accetta il login"

echo PASS

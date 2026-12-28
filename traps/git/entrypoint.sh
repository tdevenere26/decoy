#!/bin/sh
# Prepara l'azienda finta nel Gitea esca, poi avvia Gitea.
#   - marco.r       amministratore (password casuale, che nessuno conosce)
#   - deploy        utente di servizio, password GIT_DEPLOY_PASSWORD; la stessa password è scritta
#                   nell'esca SSH, in /home/deploy/.git-credentials (è così che l'attaccante la trova)
#   - infra/deploy-pipeline  repository privato, deploy lo può solo LEGGERE. Nella cronologia c'è
#                   un vecchio commit con la password del database scritta in chiaro: è
#                   l'honeytoken HT-02 (HT02_CI_DB_PASSWORD), un "segreto CI" dimenticato.
#
# La preparazione gira con un Gitea temporaneo in ascolto SOLO su 127.0.0.1: dalla rete non si
# vede niente finché non è finita. Ogni passo controlla prima cosa esiste già, quindi se un avvio
# si interrompe a metà il successivo riprende senza errori. La password di deploy viene
# riallineata a ogni avvio (se cambia nel .env, cambia anche qui).
# Alla fine Gitea parte con "exec env -u ...": né Gitea né il processo 1 del container hanno le
# password nell'ambiente.
set -eu

valid() { printf '%s' "$2" | grep -Eq '^[A-Za-z0-9._-]{8,64}$' \
  || { echo "ERRORE: $1 mancante o non valida (8-64 caratteri tra lettere, cifre, . _ -)" >&2; exit 1; }; }
valid GIT_DEPLOY_PASSWORD "${GIT_DEPLOY_PASSWORD:-}"
valid HT02_CI_DB_PASSWORD "${HT02_CI_DB_PASSWORD:-}"

# primo avvio in assoluto: una SECRET_KEY propria (altrimenti Gitea userebbe quella di default)
if [ ! -f "$GITEA_APP_INI" ]; then
  GITEA__security__SECRET_KEY=$(/usr/local/bin/gitea generate secret SECRET_KEY)
  export GITEA__security__SECRET_KEY
fi
/usr/local/bin/docker-setup.sh          # prepara app.ini dalle variabili GITEA__ (come l'originale)

G="/usr/local/bin/gitea -c $GITEA_APP_INI"
MARKER=/var/lib/gitea/.decoy-preparato

# --- Gitea temporaneo, solo locale ---
# La preparazione usa una COPIA di app.ini (stessi dati, stesso database) che cambia solo due
# cose: Gitea ascolta su 127.0.0.1 e scrive i suoi log in una cartella temporanea, buttata alla
# fine. Le variabili GITEA__ passate al solo comando "gitea web" non bastano: Gitea le ignora e
# ascolterebbe su tutte le interfacce, scrivendo nei log dell'esca. Così dalla rete non si vede
# niente finché la preparazione non è finita, e i log dell'esca (/var/log/decoy/git, su un volume
# che sopravvive a riavvii e ricreazioni del container) non contengono gli accessi della
# preparazione e non vanno mai svuotati: sono evidenze.
BOOT=$(mktemp -d)
GITEA__server__HTTP_ADDR=127.0.0.1 GITEA__log__ROOT_PATH="$BOOT/log" \
  /usr/local/bin/gitea config edit-ini --config "$GITEA_APP_INI" --apply-env --out "$BOOT/app.ini"
G_REAL=$G
G="/usr/local/bin/gitea -c $BOOT/app.ini"
$G web >/dev/null 2>&1 &
TMP_PID=$!
i=0
until curl -fs -o /dev/null http://127.0.0.1:3000/api/healthz; do
  i=$((i + 1)); [ "$i" -le 60 ] || { echo "ERRORE: Gitea non parte" >&2; exit 1; }
  sleep 1
done

# utente: lo crea se manca, altrimenti gli rimette la password indicata
user_set() { # nome email password [--admin]
  if $G admin user list 2>/dev/null | awk '{print $2}' | grep -qx "$1"; then
    $G admin user change-password --username "$1" --password "$3" --must-change-password=false >/dev/null
  else
    $G admin user create --username "$1" --email "$2" --password "$3" --must-change-password=false ${4:-} >/dev/null
  fi
}
ADMIN_PW="Adm-$(head -c 18 /dev/urandom | od -An -tx1 | tr -d ' \n')"
user_set marco.r marco.rinaldi@corp.local "$ADMIN_PW" --admin
user_set deploy deploy@corp.local "$GIT_DEPLOY_PASSWORD"

if [ ! -f "$MARKER" ]; then
  API=http://127.0.0.1:3000/api/v1
  exists() { curl -fs -o /dev/null -u "marco.r:$ADMIN_PW" "$API$1"; }
  api() { curl -fs -o /dev/null -u "marco.r:$ADMIN_PW" -H 'Content-Type: application/json' \
            -X "$1" "$API$2" -d "$3"; }
  exists /orgs/infra || api POST /orgs '{"username":"infra","full_name":"Infrastruttura IT","visibility":"private"}'
  exists /repos/infra/deploy-pipeline || \
    api POST /orgs/infra/repos '{"name":"deploy-pipeline","private":true,"description":"Deploy notturno del gestionale"}'
  api PUT /repos/infra/deploy-pipeline/collaborators/deploy '{"permission":"read"}'

  # Due commit con date e autore credibili: nel primo la password è nel file della pipeline,
  # nel secondo "è stata tolta". Ma resta nella cronologia. (--force: se un avvio precedente si
  # era fermato a metà, il contenuto viene riscritto uguale.)
  W=$(mktemp -d)
  cp -a /opt/decoy-seed/. "$W/"
  cd "$W"
  sed -i "s/__HT02__/$HT02_CI_DB_PASSWORD/" .gitea/workflows/deploy.yml
  git init -q -b main
  git config user.name "Marco Rinaldi"; git config user.email marco.rinaldi@corp.local
  git add -A
  GIT_AUTHOR_DATE="2026-10-02T17:41:09+02:00" GIT_COMMITTER_DATE="2026-10-02T17:41:09+02:00" \
    git commit -q -m "Pipeline di deploy notturno del gestionale"
  sed -i "s/PGPASSWORD: \"$HT02_CI_DB_PASSWORD\"/PGPASSWORD: \${{ secrets.DB_DEPLOY_PASSWORD }}/" \
    .gitea/workflows/deploy.yml
  GIT_AUTHOR_DATE="2026-10-03T09:12:44+02:00" GIT_COMMITTER_DATE="2026-10-03T09:12:44+02:00" \
    git commit -qam "Sposto la password del DB nei secrets"
  git push -q --force "http://marco.r:$ADMIN_PW@127.0.0.1:3000/infra/deploy-pipeline.git" main
  cd / && rm -rf "$W"
  # Gitea registra la pipeline del push in una coda, poco dopo: se si fermasse subito il Gitea temporaneo, a
  # volte l'esecuzione andrebbe persa e la pipeline non partirebbe mai (RF19)
  i=0
  until curl -fs -u "marco.r:$ADMIN_PW" "$API/repos/infra/deploy-pipeline/actions/runs" | grep -q '"path":"verifica.yml'; do
    i=$((i + 1)); [ "$i" -le 30 ] || { echo "ERRORE: la pipeline del push non è stata registrata" >&2; exit 1; }
    sleep 1
  done
  touch "$MARKER"
fi

# HT-02 anche come segreto della pipeline (RF7): è quello che il workflow usa oggi come
# secrets.DB_DEPLOY_PASSWORD. Gitea non lo mostra a nessuno, nemmeno all'amministratore: si può solo
# vedere che esiste. A ogni avvio, così segue il valore del .env.
SECRETS=http://127.0.0.1:3000/api/v1/repos/infra/deploy-pipeline/actions/secrets
curl -fs -o /dev/null -u "marco.r:$ADMIN_PW" -X PUT -H 'Content-Type: application/json' \
  -d "{\"data\":\"$HT02_CI_DB_PASSWORD\"}" "$SECRETS/DB_DEPLOY_PASSWORD"
curl -fs -u "marco.r:$ADMIN_PW" "$SECRETS" | grep -q DB_DEPLOY_PASSWORD \
  || { echo "ERRORE: segreto della pipeline non salvato" >&2; exit 1; }
echo "segreto della pipeline presente: DB_DEPLOY_PASSWORD"
unset ADMIN_PW SECRETS

# Runner della pipeline (RF19): si registra una volta sola, con un token usa e getta
RUNNER_DIR=/var/lib/gitea/runner
mkdir -p "$RUNNER_DIR"
if [ ! -f "$RUNNER_DIR/.runner" ]; then
  act_runner register --no-interactive --config /etc/act_runner.yml --instance http://127.0.0.1:3000 \
    --name runner-interno --token "$($G actions generate-runner-token)" >/dev/null 2>&1 \
    || { echo "ERRORE: runner della pipeline non registrato" >&2; exit 1; }
fi

kill -TERM "$TMP_PID"; wait "$TMP_PID" 2>/dev/null || true
G=$G_REAL
# gli hook dei repository puntano al file di configurazione con cui sono stati creati: si
# rigenerano con quello vero, prima di cancellare la copia
$G admin regenerate hooks >/dev/null
rm -rf "$BOOT"
# I log dell'esca: creati se mancano, mai svuotati (touch non tocca il contenuto). Gitea li
# creerebbe con permessi 0640: li si rende leggibili (0644, sempre senza scrittura) per Fluent Bit,
# che li legge dal volume senza essere l'utente di Gitea (passo 8)
touch /var/log/decoy/git/access.log /var/log/decoy/git/gitea.log
chmod 0644 /var/log/decoy/git/access.log /var/log/decoy/git/gitea.log
echo "esca Git pronta: infra/deploy-pipeline"

# il runner parte quando il Gitea vero risponde; come Gitea, senza password nell'ambiente
env -u GIT_DEPLOY_PASSWORD -u HT02_CI_DB_PASSWORD -u GITEA__security__SECRET_KEY sh -c '
  until curl -fs -o /dev/null http://127.0.0.1:3000/api/healthz; do sleep 1; done
  exec act_runner --config /etc/act_runner.yml daemon' &

exec env -u GIT_DEPLOY_PASSWORD -u HT02_CI_DB_PASSWORD -u GITEA__security__SECRET_KEY \
  /usr/bin/dumb-init -- $G web

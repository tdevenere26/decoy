#!/bin/bash
# Prepara l'esca a ogni avvio del container, poi lancia sshd.
# DECOY_USERS: elenco "utente:password" separati da virgola, per esempio
#   DECOY_USERS="utente1:password1,utente2:password2"
#   (nessun valore vero qui: questo file è nell'immagine e l'attaccante può leggerlo)
# Le password arrivano da fuori (Compose / API honeytoken), mai dall'immagine.
# HT03_SSH_DB_PASSWORD: honeytoken HT-03, la password del database che il job di backup
#   "ha in chiaro" in /opt/backup/backup.conf. Obbligatorio.
# HT04_SSH_PASSWORD: honeytoken HT-04, la password dell'account di servizio svc-backup, scritta
#   in un documento del pannello web. Obbligatorio.
# SSHD_LISTEN_ADDRESS: IP su cui sshd ascolta (quello della rete ssh-backend). Obbligatorio:
#   se sshd ascoltasse su tutte le interfacce, l'esca sarebbe raggiungibile senza il proxy.
set -euo pipefail

if [[ ! "${SSHD_LISTEN_ADDRESS:-}" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]]; then
  echo "ERRORE: SSHD_LISTEN_ADDRESS mancante o non valido (serve l'IP della rete ssh-backend)" >&2
  exit 1
fi
sed -i '/^ListenAddress /d' /etc/ssh/sshd_config
echo "ListenAddress ${SSHD_LISTEN_ADDRESS}" >> /etc/ssh/sshd_config

if [[ -z "${DECOY_USERS:-}" ]]; then
  echo "ERRORE: DECOY_USERS è vuota, l'esca non avrebbe utenti" >&2
  exit 1
fi

IFS=',' read -ra entries <<< "$DECOY_USERS"
for entry in "${entries[@]}"; do
  user="${entry%%:*}"
  pass="${entry#*:}"
  if [[ ! "$user" =~ ^[a-z_][a-z0-9_-]{0,31}$ || -z "$pass" || "$user" == "$entry" ]]; then
    echo "ERRORE: voce non valida in DECOY_USERS (formato utente:password)" >&2
    exit 1
  fi
  if ! id "$user" >/dev/null 2>&1; then
    useradd --create-home --shell /bin/bash "$user"
    # file finti preparati per questo utente (se esistono)
    if [[ -d "/etc/skel-decoy/$user" ]]; then
      cp -a "/etc/skel-decoy/$user/." "/home/$user/"
      chown -R "$user:$user" "/home/$user"
    fi
  fi
  echo "$user:$pass" | chpasswd
done
unset DECOY_USERS entries entry user pass

# Honeytoken HT-04 (RF4): l'account di servizio svc-backup, la cui password è scritta in un
# documento del pannello web. È un utente vero dell'esca: chi lo usa entra con una shell reale.
# Il proxy registra il login e il collettore lo riconosce come uso di HT-04 (nessun altro conosce
# questa password). Come HT-03, il valore arriva all'avvio, mai dall'immagine.
if [[ ! "${HT04_SSH_PASSWORD:-}" =~ ^[A-Za-z0-9._-]{8,64}$ ]]; then
  echo "ERRORE: HT04_SSH_PASSWORD mancante o non valida (8-64 caratteri tra lettere, cifre, . _ -)" >&2
  exit 1
fi
id svc-backup >/dev/null 2>&1 || useradd --create-home --shell /bin/bash --comment "Job di backup" svc-backup
echo "svc-backup:${HT04_SSH_PASSWORD}" | chpasswd
unset HT04_SSH_PASSWORD

# L'utente deploy usa il Gitea esca (git.corp.local) e ha salvato la password, come capita sui
# server veri: è l'anello che porta l'attaccante dall'esca SSH al repository della pipeline.
if [[ -n "${GIT_DEPLOY_PASSWORD:-}" ]] && id deploy >/dev/null 2>&1; then
  if [[ ! "$GIT_DEPLOY_PASSWORD" =~ ^[A-Za-z0-9._-]{8,64}$ ]]; then
    echo "ERRORE: GIT_DEPLOY_PASSWORD non valida (8-64 caratteri tra lettere, cifre, . _ -)" >&2
    exit 1
  fi
  echo "http://deploy:${GIT_DEPLOY_PASSWORD}@git.corp.local:3000" > /home/deploy/.git-credentials
  printf '[credential]\n\thelper = store\n[user]\n\tname = deploy\n\temail = deploy@corp.local\n' \
    > /home/deploy/.gitconfig
  chown deploy:deploy /home/deploy/.git-credentials /home/deploy/.gitconfig
  chmod 600 /home/deploy/.git-credentials
fi
unset GIT_DEPLOY_PASSWORD

# Honeytoken HT-03: la password del database scritta in chiaro nella configurazione del backup,
# come capita sui server veri. Chi la usa si fa riconoscere: il ruolo backup_job esiste solo per
# questo token, quindi un suo accesso nel log del database dice "HT-03, trovato nell'esca SSH".
# Si sostituisce la riga a ogni avvio (un riavvio non deve duplicarla).
if [[ ! "${HT03_SSH_DB_PASSWORD:-}" =~ ^[A-Za-z0-9._-]{8,64}$ ]]; then
  echo "ERRORE: HT03_SSH_DB_PASSWORD mancante o non valida (8-64 caratteri tra lettere, cifre, . _ -)" >&2
  exit 1
fi
sed -i '/^DB_PASSWORD=/d' /opt/backup/backup.conf
echo "DB_PASSWORD=${HT03_SSH_DB_PASSWORD}" >> /opt/backup/backup.conf
unset HT03_SSH_DB_PASSWORD

# RF26: i servizi di un piccolo server. Il job del backup in /etc/cron.d/backup è sospeso di proposito:
# se partisse, userebbe HT-03 e sembrerebbe un attacco.
if id admin >/dev/null 2>&1; then
  # a un riavvio il file c'è già ed è di admin: in questa cartella (con lo sticky bit) il kernel di molti
  # Linux vieta anche a root di riscriverlo (fs.protected_regular). Si toglie e si ricrea.
  rm -f /var/spool/cron/crontabs/admin
  echo '0 8 * * 1 df -h > $HOME/disco.txt' > /var/spool/cron/crontabs/admin
  chown admin:crontab /var/spool/cron/crontabs/admin
  chmod 0600 /var/spool/cron/crontabs/admin
fi
rm -f /var/run/crond.pid /run/nginx.pid
cron
nginx

# Chiavi host nuove a ogni avvio: l'esca viene ricreata dopo ogni catena di attacco.
ssh-keygen -A >/dev/null

exec "$@"

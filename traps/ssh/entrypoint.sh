#!/bin/bash
# Prepara l'esca a ogni avvio del container, poi lancia sshd.
# DECOY_USERS: elenco "utente:password" separati da virgola, per esempio
#   DECOY_USERS="admin:Estate2024!,deploy:deploy123"
# Le password arrivano da fuori (Compose / API honeytoken), mai dall'immagine.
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

# Chiavi host nuove a ogni avvio: l'esca viene ricreata dopo ogni catena di attacco.
ssh-keygen -A >/dev/null

exec "$@"

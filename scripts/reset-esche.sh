#!/usr/bin/env bash
# Riporta le esche allo stato iniziale dopo una catena d'attacco (passo 9, RS12-RS14).
#
# 1. Salva i reperti in evidenze/<data-ora>/ (cartella esclusa da Git):
#    - i log dei container (login riusciti e falliti, query, errori): con la ricreazione
#      sparirebbero, e finché Fluent Bit (passo 8) non li invia al collettore stanno solo lì;
#    - i file lasciati dall'attaccante nell'esca SSH (home e cartelle temporanee);
#    - l'elenco di tutto ciò che è cambiato nel filesystem dell'esca (docker diff).
# 2. Ricrea da zero esca SSH, database esca, pannello e Gitea: spariscono file, processi e dati
#    dell'attaccante. --renew-anon-volumes dà al database e a Gitea volumi dati nuovi (per
#    Gitea: repository riportato allo stato iniziale, anche se qualcuno è riuscito a scriverci)...
# 3. ...e i vecchi volumi vengono CANCELLATI: staccarli non basta, resterebbero sul disco con i
#    dati della catena precedente.
# Le evidenze nei volumi con nome (registrazioni del proxy, eventi del pannello, log del database
# e di Gitea) restano dove sono. Il proxy non si ricrea: è fuori dalla portata dell'attaccante.
# Si ricreano le esche che ESISTONO nel progetto, accese o fermate (anche quelle cadute durante
# la catena, per esempio per un crash o per i limiti di memoria). Quelle mai avviate restano
# spente: una catena che usa solo l'esca SSH non deve far partire, e costruire, anche pannello,
# database e Gitea.
#
# Si usa dopo ogni CATENA (lo lancia chi esegue le catene), non dopo ogni singola sessione SSH.
# Uso:  bash scripts/reset-esche.sh   (con COMPOSE_PROJECT_NAME agisce su quel progetto)
set -euo pipefail
cd "$(dirname "$0")/.."

DC="docker compose"
TRAPS=(ssh-trap db-trap web-panel git-trap)
# le trappole aggiunte come plugin (RF2): il servizio si chiama <cartella>-trap
source scripts/plugin.sh
while IFS= read -r f; do
  # non due volte: se chi chiama l'ha già messo in COMPOSE_FILE, alcune versioni di Compose si fermano
  if [[ ":${COMPOSE_FILE:-}:" != *":$f:"* ]]; then
    export COMPOSE_PATH_SEPARATOR=: COMPOSE_FILE="${COMPOSE_FILE:-docker-compose.yml}:$f"
  fi
  TRAPS+=("$(basename "$(dirname "$f")")-trap")
done < <(plugin_compose_files)
OUT="evidenze/$(date +%Y%m%d-%H%M%S)-${COMPOSE_PROJECT_NAME:-decoy}"
mkdir -p "$OUT"

# esche esistenti nel progetto ("ps -aq": anche quelle fermate; "ps -q" vedrebbe solo le accese)
present=()
for s in "${TRAPS[@]}"; do
  [[ -n "$($DC ps -aq "$s")" ]] && present+=("$s")
done
if [[ ${#present[@]} -eq 0 ]]; then
  # quasi sempre è il progetto sbagliato (COMPOSE_PROJECT_NAME non impostato o diverso)
  echo "ERRORE: nel progetto ${COMPOSE_PROJECT_NAME:-decoy} non c'è nessuna esca da ripristinare" >&2
  rmdir "$OUT"
  exit 1
fi

# volumi senza nome (anonimi) dei container che stiamo per ricreare
old_volumes=()
for s in "${present[@]}"; do
  id=$($DC ps -aq "$s")
  $DC logs --no-color --timestamps "$s" > "$OUT/$s.log" 2>&1 || true
  for v in $(docker inspect -f '{{range .Mounts}}{{if eq .Type "volume"}}{{.Name}} {{end}}{{end}}' "$id"); do
    # i volumi con nome del Compose hanno l'etichetta del progetto; quelli anonimi no
    if [[ -z "$(docker volume inspect -f '{{index .Labels "com.docker.compose.volume"}}' "$v" 2>/dev/null)" ]]; then
      old_volumes+=("$v")
    fi
  done
done
# l'elenco delle modifiche si legge anche da un container fermato; i file solo da uno acceso
if [[ -n "$($DC ps -aq ssh-trap)" ]]; then
  docker diff "$($DC ps -aq ssh-trap)" > "$OUT/ssh-trap-modifiche.txt" || true
fi
if [[ -n "$($DC ps -q ssh-trap)" ]]; then
  $DC exec -T ssh-trap tar -C / -cf - home tmp var/tmp > "$OUT/ssh-trap-file.tar" 2>/dev/null || true
fi

$DC up -d --force-recreate --renew-anon-volumes --no-deps "${present[@]}"

for v in "${old_volumes[@]+"${old_volumes[@]}"}"; do
  docker volume rm "$v" >/dev/null
done
echo "esche ripristinate: ${present[*]}"
echo "evidenze salvate in $OUT"

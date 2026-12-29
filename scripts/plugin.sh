# shellcheck shell=bash
# Trappole aggiunte come plugin (RF2): si includono da sole, basta la cartella traps/<tipo>/ con il suo
# compose.yml. Da usare con "source" dalla cartella del repository. Contratto in traps/README.md.

# File Compose dei plugin, uno per riga (niente se non ce ne sono).
plugin_compose_files() {
  local f
  for f in traps/*/compose.yml; do
    if [[ -e "$f" ]]; then printf '%s\n' "$f"; fi
  done
}

# Aggiunge al .env i token dei plugin che mancano, con valori casuali. Non cambia quelli presenti.
plugin_tokens() { # file .env
  local f v
  while IFS= read -r f; do
    for v in $(grep -oE 'COLLECTOR_TOKEN_[A-Z0-9_]+' "$f" | sort -u); do
      grep -q "^$v=." "$1" && continue
      printf '%s=%s\n' "$v" "$(openssl rand -hex 24)" >> "$1"
      echo "aggiunto $v a $1"
    done
  done < <(plugin_compose_files)
}

#!/usr/bin/env bash
# Prove di scripts/genera-env.sh (RS8) e scripts/avvia.sh (RS12). Non serve Docker: al suo posto c'è
# un comando finto che dichiara ogni volta un computer diverso.
set -euo pipefail
cd "$(dirname "$0")/../.."
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
FAIL=0
ok() { echo "[OK]   $*"; }
fail() { echo "[FAIL] $*"; FAIL=1; }

echo "== Valori casuali, unici e diversi dall'esempio"
for i in $(seq 1 20); do bash scripts/genera-env.sh "$T/env$i" >/dev/null; done
for v in HT01_DB_PASSWORD HT02_CI_DB_PASSWORD HT03_SSH_DB_PASSWORD HT04_SSH_PASSWORD GIT_DEPLOY_PASSWORD \
         EVENTS_DB_PASSWORD COLLECTOR_TOKEN_SSH DECOY_API_PASSWORD; do
  n=$(cat "$T"/env* .env.example | grep "^$v=" | sort -u | grep -c .)
  [[ "$n" == 21 ]] && ok "$v: 20 generazioni, 20 valori diversi, nessuno uguale all'esempio" || fail "$v: $n valori diversi su 21"
done
all=$(grep -hE '^(HT0|GIT_|DB_|PANEL_|EVENTS_DB|API_DB|COLLECTOR_|DECOY_API_P)' "$T/env1" | cut -d= -f2-)
[[ "$(sort -u <<<"$all" | grep -c .)" == "$(grep -c . <<<"$all")" ]] && ok "nello stesso .env nessun valore si ripete" || fail "valori ripetuti nello stesso .env"
bad=$(grep -hE '^(HT0|GIT_DEPLOY)' "$T"/env* | cut -d= -f2- | grep -cvE '^[A-Za-z0-9._-]{8,64}$' || true)
[[ "$bad" == 0 ]] && ok "le esche accettano la forma di tutti gli honeytoken" || fail "$bad valori con caratteri non ammessi"
[[ "$(cut -d= -f1 "$T/env1" | grep -v '^#')" == "$(cut -d= -f1 .env.example | grep -v '^#')" ]] \
  && ok "stesse variabili dell'esempio" || fail "variabili diverse dall'esempio"
[[ "$(stat -c %a "$T/env1" 2>/dev/null || stat -f %Lp "$T/env1")" == 600 ]] && ok "lo legge solo chi lo ha creato" || fail "permessi del .env"
before=$(cksum < "$T/env1")
if bash scripts/genera-env.sh "$T/env1" >/dev/null 2>&1 || [[ "$(cksum < "$T/env1")" != "$before" ]]; then
  fail "un .env esistente viene sovrascritto"
else
  ok "un .env esistente non viene toccato"
fi

echo "== Avvio solo su un computer che confina il root"
mkdir "$T/bin" "$T/repo"; cp -R scripts .env.example "$T/repo/"
cat > "$T/bin/docker" <<'D'
#!/usr/bin/env bash
if [[ "$1" == info ]]; then echo "$FAKE_INFO"; else echo "$*" >> "$FAKE_LOG"; fi
D
chmod +x "$T/bin/docker"
try() { # informazioni atteso descrizione
  : > "$T/log"
  local got=no
  FAKE_INFO=$1 FAKE_LOG="$T/log" PATH="$T/bin:$PATH" bash "$T/repo/scripts/avvia.sh" >/dev/null 2>&1 && got=si
  if [[ "$got" == "$2" ]] && { [[ "$got" == si ]] && [[ -s "$T/log" ]] || [[ "$got" == no && ! -s "$T/log" ]]; }; then ok "$3"; else fail "$3"; fi
}
try '29.0.1|Ubuntu 24.04|name=seccomp,profile=builtin name=cgroupns ' no "Linux senza rimappatura: non parte niente"
try '29.0.1|Ubuntu 24.04|name=seccomp,profile=builtin name=userns ' si "Linux con userns-remap: parte"
try '29.0.1|Ubuntu 24.04|name=rootless ' si "Docker rootless: parte"
try '28.1.0|Docker Desktop|name=seccomp,profile=unconfined ' si "Docker Desktop: parte"
try '27.5.1|Docker Desktop|name=seccomp ' no "Docker Engine 27: non parte niente"
[[ -s "$T/repo/.env" ]] && ok "il .env mancante viene creato" || fail "il .env non è stato creato"

echo "== Una trappola aggiunta come plugin parte con le altre (RF2)"
mkdir -p "$T/repo/traps/ftp"; cp tests/plugin/traps/ftp/compose.yml "$T/repo/traps/ftp/"
try '28.1.0|Docker Desktop|name=seccomp ' si "con il plugin si avvia"
[[ "$(cat "$T/log")" == *"-f traps/ftp/compose.yml up"* ]] && ok "il suo file Compose è incluso da solo" || fail "file del plugin non incluso: $(cat "$T/log")"
grep -qE '^COLLECTOR_TOKEN_FTP=[0-9a-f]{48}$' "$T/repo/.env" && ok "il suo token è nel .env" || fail "token del plugin mancante"

[[ "$FAIL" == 0 ]] && echo "PASS" || { echo "FALLITO"; exit 1; }

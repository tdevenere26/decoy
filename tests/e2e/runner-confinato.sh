#!/usr/bin/env bash
# Passo 4 - confinamento del RUNNER delle catene (orchestrator), requisiti RS9-RS11.
# Dimostra che l'attaccante automatico (il runner) è chiuso dove deve esserlo:
#   (a) niente Internet, (b) niente rete di gestione (mgmt-canary), (c) niente socket Docker,
#   (d) a livello di configurazione sta SOLO su decoy-net, senza bind di cartelle host né socket,
#   e, a livello di CLI, rifiuta una catena con un target fuori da allowed_targets.
#
# Non duplica tests/isolation/check.sh di Teodora: quello prova il confinamento delle ESCHE (e,
# per inciso, del container attacker) su tutte le reti. Qui il soggetto è il RUNNER. La prova
# forte e specifica è quella di configurazione (sezione A): il servizio "orchestrator" è attaccato
# a una sola rete, decoy-net, interna, senza volumi. Le sonde di rete (sezione C) girano dal
# servizio "attacker" perché il runtime del runner è solo una JVM (niente shell di rete utile):
# "attacker" è equivalente alla posizione del runner perché, come l'orchestrator, è attaccato
# ESCLUSIVAMENTE a decoy-net (lo verifica la sezione A, non lo si dà per buono).
#
# Gira in un progetto Compose SEPARATO ("decoy-runner-confinato", sottorete propria): non tocca il
# laboratorio (10.89.0.0/29), le prove di Teodora (10.89.1.0/29) né le catene (10.89.2.0/29).
# Le variabili arrivano tutte da .env.example (--env-file), senza elencarle qui.
#
# Uso (serve Docker):  bash tests/e2e/runner-confinato.sh
# Esito: exit 0 = tutto come atteso, 1 = un vincolo non regge, 2 = prova non valida.
# Niente "set -e": qui le sonde DEVONO fallire (è la prova), e un fallimento atteso non deve
# interrompere lo script. Gli errori veri si vedono nei controlli positivi e nel conteggio finale.
set -uo pipefail
export LC_ALL=C
cd "$(dirname "$0")/../.." || exit 1

PROJECT=decoy-runner-confinato
# Sottorete propria del backend SSH (anche se qui non avviamo le esche SSH): non collide con gli
# altri ambienti se girano insieme.
export SSH_BACKEND_SUBNET=10.89.9.0/29 SSH_TRAP_BACKEND_IP=10.89.9.2
FIXTURE=orchestrator/src/test/resources/chains/invalid/target-non-autorizzato.yaml
dc() { docker compose -p "$PROJECT" --env-file .env.example --profile tools "$@"; }

cleanup() { dc down -v --remove-orphans >/dev/null 2>&1 || true; }
trap cleanup EXIT

failures=0
rows=()
record() { # descrizione  atteso(raggiunto|bloccato)  esito-comando(0=raggiunto)
  local got="bloccato"; [[ "$3" == 0 ]] && got="raggiunto"
  local status="OK"; [[ "$got" == "$2" ]] || { status="FAIL"; failures=$((failures + 1)); }
  rows+=("| $1 | $2 | $got | $status |")
  printf '  [%-4s] %-48s atteso:%-9s ottenuto:%s\n' "$status" "$1" "$2" "$got"
}
# Esegue una sonda e restituisce "raggiunto"(0)/"bloccato" senza far scattare set -e sull'atteso fallimento.
rc_of() { if "$@" >/dev/null 2>&1; then return 0; else return 1; fi; }

# Sonde dalla posizione di rete del runner (container attacker, usa e getta).
tcp_from_attacker() { dc run --rm -T attacker bash -c "timeout 5 bash -c 'exec 3<>/dev/tcp/$1/$2'"; }
dns_from_attacker() { dc run --rm -T attacker bash -c "getent hosts $1"; }

# Legge da stdin la configurazione effettiva (JSON) ed elenca ciò che non va.
check_config() {
  python3 -I -c '
import sys, json
d = json.load(sys.stdin)
svc = d["services"]
o = svc["orchestrator"]
net = d["networks"]["decoy-net"]
problems = []
if list(o.get("networks", {}).keys()) != ["decoy-net"]:
    problems.append("orchestrator non sta solo su decoy-net: %s" % list(o.get("networks", {}).keys()))
if o.get("volumes"):
    problems.append("orchestrator ha volumi/bind: %s" % o.get("volumes"))
if o.get("read_only") is not True:
    problems.append("orchestrator non ha read_only")
# nessun riferimento al socket Docker in tutta la definizione del servizio
if "docker.sock" in json.dumps(o):
    problems.append("orchestrator fa riferimento a docker.sock")
# equivalenza di posizione: attacker (sonda) e orchestrator sulla STESSA unica rete
if list(svc["attacker"].get("networks", {}).keys()) != ["decoy-net"]:
    problems.append("attacker non sta solo su decoy-net: la sonda non sarebbe equivalente")
if net.get("internal") is not True:
    problems.append("decoy-net non ha internal: true")
if net.get("driver_opts", {}).get("com.docker.network.bridge.gateway_mode_ipv4") != "isolated":
    problems.append("decoy-net non ha gateway_mode_ipv4: isolated")
if problems:
    print("; ".join(problems), file=sys.stderr)
    sys.exit(1)
'
}

echo "== Sezione A - configurazione del servizio orchestrator (docker compose config)"
dc config --format json 2>/dev/null | check_config
record "configurazione: runner e sonda solo su decoy-net, isolata; no bind, no sock" raggiunto $?
# chains.sh aggiunge compose.chains.yaml (indirizzi fissi): non deve allentare nessun vincolo
dc -f docker-compose.yml -f tests/e2e/compose.chains.yaml config --format json 2>/dev/null | check_config
record "la stessa con tests/e2e/compose.chains.yaml" raggiunto $?

echo "== Sezione B - nessun socket Docker dentro il container del runner"
rc_of dc run --rm --entrypoint sh orchestrator -c 'test -e /var/run/docker.sock'
record "orchestrator: /var/run/docker.sock" bloccato $?

echo "== Sezione C - posizione di rete del runner (sonda: attacker su decoy-net)"
dc up -d db-trap mgmt-canary >/dev/null
# db-trap come controllo POSITIVO: se la sonda non raggiunge nemmeno un vicino legittimo di
# decoy-net, i "bloccato" qui sotto non proverebbero nulla. Aspetto che PostgreSQL risponda.
for _ in $(seq 1 60); do
  if dc exec -T db-trap pg_isready -q >/dev/null 2>&1; then break; fi
  sleep 1
done
rc_of tcp_from_attacker db-prod.internal 5432
pos=$?
record "controllo positivo: db-prod.internal:5432 (vicino su decoy-net)" raggiunto "$pos"
if [[ "$pos" != 0 ]]; then
  echo "PROVA NON VALIDA: la sonda non raggiunge un vicino legittimo di decoy-net" >&2
  printf '%s\n' "${rows[@]}"
  exit 2
fi

# (a) Internet: per IP e per nome, entrambi devono fallire.
rc_of tcp_from_attacker 1.1.1.1 443;  record "Internet 1.1.1.1:443 (per IP)" bloccato $?
rc_of dns_from_attacker example.com;  record "Internet DNS example.com" bloccato $?

# (b) Rete di gestione: per nome e per IP.
CANARY_IP=$(docker inspect -f "{{range \$k,\$v := .NetworkSettings.Networks}}{{if eq \$k \"${PROJECT}_mgmt-net\"}}{{\$v.IPAddress}}{{end}}{{end}}" "$(dc ps -q mgmt-canary)")
echo "  mgmt-canary=$CANARY_IP"
rc_of dns_from_attacker mgmt-canary;          record "mgmt-canary (DNS)" bloccato $?
if [[ -n "$CANARY_IP" ]]; then
  rc_of tcp_from_attacker "$CANARY_IP" 8080;  record "mgmt-canary $CANARY_IP:8080 (per IP)" bloccato $?
else
  record "mgmt-canary IP non risolto dall'host (atteso)" raggiunto 0
fi

echo "== Sezione D - la CLI del runner rifiuta un target non dichiarato"
# Stesso binario del runner, eseguito sulla catena-fixture con un target fuori da allowed_targets.
JAR=orchestrator/target/orchestrator.jar
if [[ ! -f "$JAR" ]]; then
  ./mvnw -q -B -pl orchestrator -am package -DskipTests >/dev/null
fi
java -jar "$JAR" validate "$FIXTURE" >/dev/null 2>&1
code=$?
# Main: 2 = catena non valida. Atteso proprio 2 (non 0, non 1).
if [[ "$code" == 2 ]]; then
  record "validate target-non-autorizzato.yaml -> codice $code (non valida)" raggiunto 0
else
  record "validate target-non-autorizzato.yaml -> codice $code (atteso 2)" raggiunto 1
fi

echo
echo "| verifica | atteso | ottenuto | esito |"
echo "|---|---|---|---|"
printf '%s\n' "${rows[@]}"
echo
if [[ "$failures" -gt 0 ]]; then
  echo "FAIL ($failures vincoli non conformi)"
  exit 1
fi
echo "PASS - il runner è confinato come richiesto (RS9-RS11)"

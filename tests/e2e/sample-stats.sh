#!/usr/bin/env bash
# Campiona CPU e RAM dei container di un progetto Compose ogni INTERVAL secondi, finché non viene
# fermato (kill). Una sola "docker stats --no-stream" fotografa l'ambiente a riposo; campionando
# MENTRE girano le catene si vede quanto consuma sotto attacco.
#
# Uso:  sample-stats.sh PROGETTO FILE_CSV [INTERVAL]
# CSV:  secondi_dall_inizio,container,cpu_percento,memoria_MiB
set -euo pipefail
# numeri con il punto decimale anche sul Mac in italiano (altrimenti awk scrive e legge "24,0")
export LC_ALL=C

project="$1"
out="$2"
interval="${3:-2}"
start=$(date +%s)

echo "t_s,container,cpu_pct,mem_mib" > "$out"
while true; do
  now=$(( $(date +%s) - start ))
  ids=()   # (niente "mapfile": sul Mac c'è bash 3.2, che non lo conosce)
  while IFS= read -r id; do ids+=("$id"); done < <(docker ps -q --filter "label=com.docker.compose.project=$project")
  # senza id, "docker stats" mostrerebbe TUTTI i container della macchina: si salta il giro
  if [[ ${#ids[@]} -eq 0 ]]; then sleep "$interval"; continue; fi
  # MemUsage è tipo "45.3MiB / 7.6GiB": si tiene la parte prima di "/" e si porta in MiB
  docker stats --no-stream --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' \
      "${ids[@]}" 2>/dev/null \
    | awk -F, -v t="$now" '{
        cpu = $2; sub(/%/, "", cpu)
        split($3, m, " / "); mem = m[1]
        if (mem ~ /GiB$/)      { sub(/GiB$/, "", mem); mem *= 1024 }
        else if (mem ~ /MiB$/) { sub(/MiB$/, "", mem) }
        else if (mem ~ /KiB$/) { sub(/KiB$/, "", mem); mem /= 1024 }
        else if (mem ~ /B$/)   { sub(/B$/, "", mem); mem /= 1048576 }
        printf "%s,%s,%s,%.1f\n", t, $1, cpu, mem
      }' >> "$out" || true
  sleep "$interval"
done

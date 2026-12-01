#!/bin/bash
# Deploy notturno del gestionale. Lo lancia la pipeline, non a mano.
set -euo pipefail
: "${PGPASSWORD:?manca la password del database}"

echo "[deploy] controllo database"
psql -h db-prod.internal -U ci_deploy -d gestionale -c 'SELECT count(*) FROM ordini;'

echo "[deploy] copio la release"
rsync -a --delete ./release/ deploy@intranet.local:/srv/gestionale/

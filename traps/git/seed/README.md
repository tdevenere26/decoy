# deploy-pipeline

Deploy notturno del gestionale interno (`intranet.local`).

- `deploy.sh` copia l'ultima versione sul server e lancia le migrazioni sul database
  `db-prod.internal` con l'utente `ci_deploy`.
- La pipeline gira ogni notte alle 02:30 (vedi `.gitea/workflows/deploy.yml`).

Per problemi: Marco Rinaldi (marco.rinaldi@corp.local).

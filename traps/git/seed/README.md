# deploy-pipeline

Deploy notturno del gestionale interno (`intranet.local`).

- `deploy.sh` copia l'ultima versione sul server e lancia le migrazioni sul database
  `db-prod.internal` con l'utente `ci_deploy`.
- Il deploy (`.gitea/workflows/deploy.yml`) per ora si lancia a mano.
- `verifica.yml` controlla gli script a ogni modifica.

Per problemi: Marco Rinaldi (marco.rinaldi@corp.local).

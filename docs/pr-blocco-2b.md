## Blocco 2b — Gitea esca e honeytoken HT-02 (Membro 1, passo 7, parte Git)

Requisito RF19: un server Git locale attivabile negli scenari, che genera gli eventi attesi quando qualcuno ci interagisce. È la catena "database/pipeline".

### Cosa contiene
- `traps/git`: un Gitea 1.27.3 vero, in versione rootless (gira come utente normale, senza capability). Sulla rete delle esche si chiama `git.corp.local:3000`.
  - Senza login non mostra niente.
  - Il repository privato `infra/deploy-pipeline` è leggibile dall'utente `deploy`. Nella sua cronologia c'è la password del database scritta in chiaro: è l'**honeytoken HT-02**, un "segreto CI" dimenticato.
  - `deploy` non può creare repository, organizzazioni o pacchetti.
  - SSH, iscrizioni, Actions, migrazioni e pacchetti sono spenti, e i webhook non possono chiamare nessun indirizzo.
- **Esca SSH**: l'utente `deploy` ha `~/.git-credentials` verso il Gitea. È l'anello che collega l'esca SSH alla pipeline.
- **Database esca**: nuovo ruolo `ci_deploy`, con password HT-02. Può solo leggere gli ordini e ha gli stessi limiti di `backup`.
- **Eventi**: `access.log` (indirizzo, utente, richiesta, stato, programma usato) e `gitea.log` (login sbagliati), nel volume `git-logs`. Gli accessi fatti durante la preparazione dell'esca non finiscono tra gli eventi.
- **Test**: `tests/e2e/git-pipeline.sh` ripercorre la catena completa e controlla gli eventi. Confinamento, hardening e ripristino ora coprono anche il Gitea. Ci sono 2 nuovi test Java sul ruolo `ci_deploy`.

### Cosa cambia per voi
- **`.env`**: due variabili nuove, `GIT_DEPLOY_PASSWORD` e `HT02_CI_DB_PASSWORD` (vedi `.env.example`).
- **Per la catena C (Roberta)**:
  - indirizzo del Gitea: `http://git.corp.local:3000`;
  - repository: `infra/deploy-pipeline`;
  - credenziali: dentro l'esca SSH come `deploy`, nel file `~/.git-credentials`;
  - segreto: nella cronologia (`git log -p`), riga `PGPASSWORD`;
  - con quel segreto ci si collega al database: `psql -h db-prod.internal -U ci_deploy -d gestionale`.
- **Per lo schema degli eventi (Libera)**: un clone con password sbagliata lascia due righe da collegare. In `access.log` c'è la riga con l'indirizzo e lo stato 401 (utente `-`); in `gitea.log` c'è quella con l'utente, senza indirizzo.

### Prove
Superano tutte la prova: `tests/e2e/git-pipeline.sh`, `tests/e2e/web-db.sh`, `tests/e2e/ssh-recording.sh`, `tests/hardening/check.sh`, `tests/isolation/check.sh` e `./mvnw verify` (33 test del pannello). È stata fatta una revisione indipendente, e ogni problema trovato è stato corretto con un test che prima falliva.

🤖 Generated with [Claude Code](https://claude.com/claude-code)

https://claude.ai/code/session_01KCevemuv1hAqsNbiatYmpo

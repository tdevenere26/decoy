## Blocco 3 — Hardening e ripristino delle esche (Membro 1, passo 9)

Requisiti RS7 e RS12–RS14: container senza privilegi, risorse limitate, nessun socket Docker né cartella dell'host montata, ripristino dopo ogni catena d'attacco.

### Cosa contiene
- `docker-compose.yml`: ogni servizio ha `cap_drop: [ALL]` e `no-new-privileges`. Le sole capability aggiunte sono quelle che servono davvero, una per una e con il motivo accanto: esca SSH (CHOWN, DAC_OVERRIDE, FOWNER, SETUID, SETGID, SYS_CHROOT, AUDIT_WRITE) e database esca (CHOWN, DAC_OVERRIDE, FOWNER, SETUID, SETGID). Ogni servizio ha limiti di CPU, RAM e processi. L'esca SSH ha anche un tetto di spazio su `/tmp` e `/var/tmp`. Il proxy gira in sola lettura.
- `scripts/reset-esche.sh`: salva i reperti in `evidenze/` (log dei container, file lasciati dall'attaccante, elenco delle modifiche), ricrea da zero esca SSH, database esca e pannello e cancella il vecchio volume dati del database. Registrazioni ed eventi restano dove sono.
- `tests/hardening/check.sh` (nuovo):
  - controlla la configurazione di **tutti** i servizi del compose, compresi quelli che aggiungerete voi;
  - verifica i privilegi effettivi dentro i container;
  - lancia una fork bomb (fermata al limite di 200 processi, mentre il proxy continua a rispondere) e una scrittura di 200 MB in `/tmp` (fermata dal limite);
  - prova il ripristino e un riavvio.
- `tests/isolation/check.sh`: nuova riga che controlla che `srv-backup-01` indichi solo il proxy, così il problema dell'hostname non può tornare.

### Cosa cambia per voi
- **Ogni servizio nuovo nel `docker-compose.yml`** deve avere `<<: *minimi-privilegi` (oppure `cap_drop: [ALL]` e `security_opt: [no-new-privileges:true]`) e i tre limiti `cpus`, `mem_limit`, `pids_limit`. Altrimenti `tests/hardening/check.sh` diventa rosso. Le capability in più vanno aggiunte a `allowed_caps` nel test, con il motivo.
- **Nessun servizio può montare il socket Docker o una cartella dell'host.** Il ripristino (`scripts/reset-esche.sh`) va quindi lanciato da fuori dai container, cioè dal Terminale o dal job della CI, tra una catena e l'altra.
- La cartella `evidenze/` è esclusa da Git: contiene dati degli attacchi.

### Prove
`tests/hardening/check.sh`, `tests/e2e/ssh-recording.sh`, `tests/e2e/web-db.sh` e `tests/isolation/check.sh` passano. È stata fatta una revisione indipendente, e ogni problema trovato è stato corretto con un test che prima falliva.

🤖 Generated with [Claude Code](https://claude.com/claude-code)

https://claude.ai/code/session_01KCevemuv1hAqsNbiatYmpo

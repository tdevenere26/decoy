## Raccolta degli eventi con Fluent Bit (passo 8, fine)

Chiude il passo 8: gli eventi delle quattro esche arrivano nel database eventi da soli, con
l'origine attribuita e senza un percorso dalle esche verso la raccolta (RS7).

### Cosa cambia
- Nuovo servizio `log-shipper` (Fluent Bit 5.2.2, immagine `decoy/log-shipper`): legge i log dai
  volumi `web-logs`, `db-logs`, `git-logs`, `ssh-logs` **in sola lettura** e li invia al
  collettore, un'uscita per esca, ciascuna con il token della sua sorgente. Solo su `mgmt-net`,
  nessuna capability, file system in sola lettura. I token arrivano dal `.env`, mai nell'immagine.
- Volume `shipper-state`: fin dove è stato letto ogni file e le righe non ancora consegnate.
  Dopo un riavvio non si rileggono le righe già inviate; con il collettore spento le righe
  aspettano e arrivano dopo; un invio ripetuto non crea doppioni (event_id ricavato dalla riga).
- `traps/git/entrypoint.sh`: Gitea crea i suoi log con permessi 0640, illeggibili per Fluent Bit;
  ora sono 0644 (leggibili, mai scrivibili da altri).
- Nuova prova `tests/e2e/raccolta-eventi.sh` (sottorete `.8`), nel job e2e di isolation.
- `tests/hardening/check.sh`: controlla anche l'immagine `decoy/log-shipper`.

### Prove
`bash tests/e2e/raccolta-eventi.sh`: attacco su pannello web (login con sqlmap, SQL injection,
path traversal), database esca (HT-01/02/03 e password sbagliata), Gitea (clone) e SSH (login
sbagliato e comando): ogni azione è nel database con la trappola giusta e l'IP dell'attaccante,
nessuna riga respinta, nessun doppione dopo il riavvio di Fluent Bit, nessun evento perso con il
collettore spento, collettore e Fluent Bit irraggiungibili dalla rete delle esche.
Controprova: con i token di web e database scambiati nella configurazione di Fluent Bit la prova
fallisce (gli eventi web non arrivano come web-01).

### Per chi ha già il laboratorio
`docker compose up -d --build`: Fluent Bit legge dall'inizio i log già presenti nei volumi.

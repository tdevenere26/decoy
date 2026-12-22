## Passo 5 (Membro 1): honeytoken HT-03 nell'esca SSH

Finora l'esca SSH non conteneva nessun honeytoken: in `/opt/backup/backup.conf` c'era ancora la riga segnaposto "al passo 5 qui verrà scritto un honeytoken all'avvio".

### Cosa contiene
- **HT-03**: l'esca scrive all'avvio in `/opt/backup/backup.conf` la riga `DB_PASSWORD=…`, cioè la password in chiaro del job di backup, come sui server veri. Il valore arriva da `HT03_SSH_DB_PASSWORD`, poi viene tolto dall'ambiente e non è mai nell'immagine. A un riavvio la riga si sostituisce invece di ripetersi. `DB_HOST=db-prod.internal` resta com'era, perché la catena di Roberta ne dipende.
- **Ruolo `backup_job`** nel database esca, creato solo per HT-03: può leggere tutte le tabelle (serve a `pg_dump`) ma non scrivere, con gli stessi limiti di `backup`. Dal suo nome nel log del database si capisce che il token usato è HT-03 e che l'attaccante l'ha trovato nell'esca SSH.
- **Client PostgreSQL 17 nell'esca**: quello di Debian 12 è il 15, e `pg_dump` si rifiutava di funzionare con il database esca ("server version mismatch"), mentre `backup.log` racconta backup riusciti. Era un'incoerenza che un attaccante avrebbe notato. Ora `backup.sh` funziona davvero e usa `DB_PASSWORD`.
- **Password tolta da un commento**: il commento di esempio in `traps/ssh/entrypoint.sh`, che è dentro l'immagine, conteneva la password di `admin` di `.env.example`. L'ha trovata la nuova prova sulle immagini.
- **Test**:
  - `tests/e2e/ssh-honeytoken.sh` (progetto `decoy-e2e-ht`, sottorete `10.89.7.0/29`) prova il percorso completo: ricognizione da `notes.txt` a `backup.conf`, accesso al database con HT-03 (DELETE negato, password sbagliata respinta), `pg_dump` dall'esca, log del database, token assente dall'immagine e dall'ambiente, riavvio e cambio del token dopo il ripristino;
  - `tests/hardening/check.sh` ha la nuova sezione 1b: cerca tutte le password e gli honeytoken (quelli del test e quelli di `.env.example`) nel file system e nella configurazione delle 5 immagini;
  - la nuova prova è nel job `e2e` di `isolation.yml`.
- **README**: tabella degli honeytoken (dove si trovano, cosa aprono, come se ne riconosce l'uso).

### Cosa cambia per voi
- **Aggiungete al vostro `.env`** la riga `HT03_SSH_DB_PASSWORD=` con un valore vostro (vedi `.env.example`). Senza, `docker compose` si ferma.
- **Roberta:** `backup.conf` ora ha anche `DB_USER=backup_job` e `DB_PASSWORD`; `DB_HOST` è invariato e `chains.sh` dà `esempio.yaml | OK`. `.env.example` ha una variabile nuova, `HT03_SSH_DB_PASSWORD`, già letta dal tuo `--env-file .env.example`.

### Prove
- `ssh-honeytoken.sh`: PASS tre volte di fila.
- **Prove di mutazione:**
  - se l'esca non scrive il token, il test fallisce al punto 1;
  - se il ripristino non ricrea il database, il test fallisce al punto 6;
  - la sezione 1b ha trovato davvero una password in un'immagine (il commento corretto qui).
- **Simulazione di `isolation.yml`:** shellcheck, confinamento (105 OK), hardening e i 4 e2e passano.
- **`chains.sh`:** `esempio.yaml | OK`.
- **Sul Mac:** ripetuti `ssh-honeytoken.sh`, hardening, `chains.sh` e la CI.

## RF4: honeytoken HT-04, credenziali SSH trovate nel pannello

Chi entra nel pannello web trova tra i documenti `accesso-server-backup.txt`, con utente e password
di un account di servizio del server dei backup. Quell'account (`svc-backup`) esiste davvero
nell'esca SSH: chi usa la password entra con una shell vera, il proxy registra il login e il
collettore lo trasforma in un uso dell'honeytoken HT-04. Nessun altro conosce quella password,
quindi ogni login con `svc-backup` è un attaccante che ha letto il documento.

### Cosa cambia

| Parte | Modifica |
|---|---|
| `traps/ssh/entrypoint.sh` | crea `svc-backup` con la password `HT04_SSH_PASSWORD` (8-64 caratteri tra lettere, cifre, `.` `_` `-`), poi la toglie dall'ambiente |
| pannello web | all'avvio scrive `/documenti/accesso-server-backup.txt` (`decoy.ht04-password`) |
| collettore | `ssh.auth.success` con un account honeytoken diventa `honeytoken_used`, `token_id` HT-04, `location` dal catalogo |
| `01_schema.sql` | una riga nel catalogo: `('HT-04', 'credenziale', 'web-01:/documenti/accesso-server-backup.txt')` (43 caratteri) |
| `docker-compose.yml`, `.env.example` | `HT04_SSH_PASSWORD` per `ssh-trap` e `web-panel` |
| prove | `HT04_SSH_PASSWORD` in git-pipeline, raccolta-eventi, ssh-honeytoken, ssh-recording, web-db, hardening e isolation |

`placed_in` ha la stessa forma di HT-01 (`web-01:/documenti/<file>`), così il riconoscimento della
lettura del documento funziona come per HT-01.

### Attenzione per chi avvia Compose

Da questa PR Compose vuole `HT04_SSH_PASSWORD` anche per avviare solo una parte dei servizi.
Chi ha un `.env` deve aggiungere la riga (vedi `.env.example`). Le prove che impostano le
variabili da sole devono impostare anche questa: `tests/collector/compose.sh` e
`tests/e2e/correlazione.sh` le aggiornano Roberta e Libera sui loro rami.

### Prove

- unità: `SshAdapterTest` (login con svc-backup → `honeytoken_used` HT-04; login fallito o altro
  utente → nessun token; token fuori catalogo → riga respinta), `WebPanelIntegrationTest`
  (documento HT-04 creato e scaricabile)
- `ssh-honeytoken.sh`, passo 7: con la password di HT-04 si entra come svc-backup dal proxy; una
  password sbagliata è respinta; HT-04 non è nel file system dell'immagine né nell'ambiente di
  sshd; il proxy registra login e tentativo senza la password
- `raccolta-eventi.sh`: nel database degli eventi arriva `honeytoken_used` HT-04 da `ssh-01`
- tutte verdi sul ramo (Docker Linux): ssh-honeytoken 8 OK, raccolta-eventi 20 OK, ssh-recording 9 OK,
  web-db 13 OK, git-pipeline 12 OK, dashboard 7 OK, isolation 187 OK e 0 FAIL, hardening 13 OK,
  catene di attacco completate; Maven collettore e pannello (58 + 34 prove)

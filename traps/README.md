# Aggiungere una trappola (RF2)

Una trappola nuova è un plugin: si aggiungono i file qui sotto e non se ne modifica nessuno. `<tipo>` è
una parola in minuscolo, per esempio `ftp`.

| File | Contenuto |
|---|---|
| `traps/<tipo>/Dockerfile` | l'immagine dell'esca |
| `traps/<tipo>/compose.yml` | il servizio `<tipo>-trap`, con i limiti delle altre esche, e i suoi agganci a Fluent Bit e al collettore |
| `traps/<tipo>/fluent-bit.conf` | da dove si legge il log e con quale token si invia |
| `traps/<tipo>/trap.yaml` | una riga: `<tipo>-01: <tipo>` |
| `collector/src/main/java/it/poliba/decoy/collector/adapter/<Tipo>Adapter.java` | `@Component` che implementa `LogAdapter`: traduce una riga di log in un evento |

`scripts/avvia.sh` trova la cartella da solo, crea il token `COLLECTOR_TOKEN_<TIPO>` nel `.env` e avvia
tutto; `scripts/reset-esche.sh` ripristina anche la trappola nuova; la dashboard la mostra con il suo
nome. Il log deve contenere almeno una riga ogni 30 secondi, altrimenti la trappola risulta ferma.

L'esempio completo è in `tests/plugin/`: un server FTP. `tests/e2e/nuova-trappola.sh` lo copia in un
repository pulito, controlla che nessun file esistente sia cambiato, lo attacca e aspetta l'allarme.

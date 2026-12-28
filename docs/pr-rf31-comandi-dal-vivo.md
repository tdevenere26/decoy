## RF31: comandi e output delle sessioni SSH al collettore in tempo reale

Finora del terminale SSH il collettore riceveva solo apertura e chiusura della sessione; i comandi
si potevano rileggere solo dalla registrazione `.cast`. Ora ogni comando digitato e l'output
dell'esca arrivano al collettore mentre la sessione è ancora aperta.

> Questa PR parte da `m1/requisiti` (RF4, PR #24): si unisce dopo quella.

### Come funziona

Il proxy SSH scrive due nuovi tipi di riga in `events.jsonl`, che Fluent Bit già invia:

| Riga del proxy | Quando | Evento nel collettore |
|---|---|---|
| `ssh.input` | a ogni Invio: la riga digitata, con Backspace, Ctrl-U e Ctrl-C applicati e le sequenze di escape (frecce, tasti funzione) scartate | `ssh_command`, `stream` = `input` |
| `ssh.output` | ogni 500 ms, prima di ogni comando e alla chiusura; pezzi da al massimo 2000 caratteri, niente tagliato | `ssh_command`, `stream` = `output` |

Ogni evento ha `seq`, il numero progressivo nella sessione (ordine tra comandi e output),
`text` e il nome della registrazione `.cast`. Gli eventi arrivano prima di `ssh.session.close`.

- **Password:** la riga digitata dopo una richiesta di password ("Password:", "[sudo] password
  for…", "passphrase…:") diventa `[nascosto]`.
- **Limiti:** il testo completato con Tab si vede nell'output, non nella riga digitata; la
  registrazione `.cast` resta la copia fedele di tutto.
- **Schema:** `ssh_command` era già nell'enum di `event.schema.json` e non era usato: lo schema
  non cambia. Non cambiano `CorrelationService`, `IngestService`, `TechniqueMap` (`ssh_command`
  resta senza tecnica MITRE).

### File toccati

- proxy: `LiveTranscript` (nuovo), `AsciicastWriter` (passa il testo decodificato),
  `SessionEvents` (`ssh.input`/`ssh.output`), `ProxyCommand` (crea e chiude la trascrizione)
- collettore: `SshAdapter`, due casi in più
- prove: `LiveTranscriptTest` (nuovo), `ProxyServerTest`, `FakeTarget` (un finto `sudo`),
  `SshAdapterTest`, `tests/e2e/raccolta-eventi.sh`

### Prove

- Maven: 99 prove tra collettore e proxy, tutte verdi. `ProxyServerTest` controlla che comando e
  output siano già negli eventi a sessione aperta, che la password data a `sudo` non compaia mai
  e che `seq` cresca
- `raccolta-eventi.sh`: nel database degli eventi arrivano la riga `hostname` digitata nella
  shell e l'output di `cat /opt/backup/backup.conf`
- verdi anche: ssh-recording, ssh-honeytoken, dashboard, web-db, git-pipeline, isolation,
  hardening, catene; `correlazione.sh` e `tests/collector/compose.sh` verdi con
  `HT04_SSH_PASSWORD` impostata (la riga che aggiungono Roberta e Libera)

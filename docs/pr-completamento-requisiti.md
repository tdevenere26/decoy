## Completamento dei requisiti: RF4, RF7, RF19, RF21, RF26, RF27, RF29, RF31, RS12, RS15, RNF1, RNF2, RNF8

Contiene anche le PR #24 (RF4) e #25 (RF31), aggiornate al `main` con il collettore e l'orchestratore.

| Requisito | Prima | Ora |
|---|---|---|
| RF27 | SQL injection solo nella ricerca, login parametrizzato | anche il login è vulnerabile (query concatenata). La catena A entra con `admin' --`. L'attacco nel campo password è segnalato senza riportarne il testo |
| RF4 | nessun login SSH con honeytoken | HT-04: account `svc-backup`, password in un documento del pannello |
| RF31 | solo apertura e chiusura della sessione | ogni riga digitata e l'output al collettore mentre la sessione è aperta |
| RF26 | niente job pianificati né servizio web | `cron`, crontab di `admin` e `nginx` veri; il web risponde solo dall'interno dell'esca |
| RF7 | HT-02 solo nella cronologia Git | anche nei segreti della pipeline (`DB_DEPLOY_PASSWORD`) |
| RF21 | banner e User-Agent non impostabili | campo `client` nella catena; il confronto controlla che compaiano negli eventi |
| RF29 | assente | `run --variant N`: ordine, pause e client diversi; indirizzo diverso a ogni esecuzione |
| RNF8 | assente | in CI la catena D tre volte di fila |
| RNF1, RNF2 | non misurati | esca → database 0,3 s; dashboard entro 3 s; avvio 15 s |
| RS15 | le registrazioni `.cast` non scadevano | le cancella il proxy, con lo stesso `EVENTS_RETENTION` degli eventi |
| RS12 | non documentato | `mgmt-canary` non è più root; eccezioni e uso su Linux in `tests/isolation/README.md` |

### Altre correzioni

- **gitleaks:** eccezione per due valori di prova delle catene e del collettore. Senza, il job
  `segreti` su `main` è rosso.
- **HT-04 su un laboratorio esistente:** il collettore aggiunge la riga al catalogo all'avvio.
- **RS17:** le query del pannello, anche sbagliate, non vanno più nel log del database, perché
  conterrebbero la password digitata.

### File di altri moduli

`orchestrator/`, `scenarios/`, `chain.schema.json`, `chains.sh`, `e2e.yml` (Roberta); `WebAdapter`,
`SshAdapter`, `SchemaUpgrade`, `01_schema.sql`, `db-schema.sh` (Libera). `event.schema.json`,
`CorrelationService`, `IngestService` e `TechniqueMap` non cambiano.

### RF19 e RS12

- **RF19:** un runner dentro `git-trap` esegue da solo il workflow `verifica` a ogni creazione dell'esca; la
  catena C ne controlla l'esito. Il workflow `deploy`, che usa HT-02, si lancia solo a mano.
- **RS12:** il job `hardening` gira con `userns-remap`: nessun processo delle esche è root sull'host, nemmeno
  `sshd`. Dettagli in `docs/pr-rf19-rs12.md`.

### Limiti dichiarati

- **RS12 su Linux:** `userns-remap` è un'impostazione di Docker, va attivata da chi installa
  (`tests/isolation/README.md`). Con Docker Desktop non serve.
- **RF29:** nelle catene D, E e `web-db` l'ordine non cambia, perché ogni step usa un dato del
  precedente.

### Prima di avviare

Nel `.env` serve `HT04_SSH_PASSWORD` (vedi `.env.example`). Nessun volume da cancellare.

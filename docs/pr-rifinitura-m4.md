## Cosa cambia

Il resto dei punti di Arianna dell'audit (A6–A10, A4) e RF32. L'ho fatto io, con l'accordo di
Arianna. Un commit per punto.

| Punto | Cosa |
|---|---|
| A6 | `compose.dashboard,yml` → `compose.dashboard.yml`. L'API legge il database eventi come `api_ro`, che ha sola lettura, non vede `trap_tokens` né il valore degli honeytoken e ha al massimo 20 connessioni (`collector/db/02_api_ro.sh`). API su `events-net` + `api-net`, dashboard su `api-net` + `ui-net`: nessuna delle due su `mgmt-net`. Porta della dashboard solo su 127.0.0.1 (cambiabile con `DASHBOARD_PORT`). Variabili `DECOY_API_USER`, `DECOY_API_PASSWORD`, `API_DB_PASSWORD` in `.env.example`. Immagine della dashboard costruita con `npm ci` dal lockfile. Nuova prova `tests/e2e/dashboard.sh`. |
| A7 | Replay. Una stringa di controllo mai chiusa non nasconde più il resto della sessione. Le righe del `.cast` con un'altra forma (`[1]`) si saltano, invece di dare errore 500. IN/OUT stanno in una colonna propria, così un output che imita una riga IN resta OUT. |
| A8 | JaCoCo in tutti i moduli, soglia 70% delle righe; la CI carica tutti i report. |
| A9 | `setup-node`, `gitleaks-action` e l'immagine di Semgrep fissati a commit o digest. |
| A4 | Il job `segreti` controlla anche tutta la storia, con gitleaks 8.24.3 (immagine fissata per digest). |
| A10 | `docs/main.tex` con gli otto capitoli dell'avviso di consegna. Compila. Le parti mancanti sono riquadri rossi "Da completare", con responsabile e documenti di partenza. |
| RF32 | `GET /api/stats` e pagina Riepilogo: interazioni e tecniche ATT&CK più osservate per trappola. |

## Prove (in locale, 28/12/2026)

Vedi la tabella nel messaggio della PR: `./mvnw -B verify` (tutti i moduli, copertura per
modulo), `tests/e2e/dashboard.sh`, `tests/collector/compose.sh`, `tests/e2e/raccolta-eventi.sh`,
`tests/isolation/check.sh`, `tests/hardening/check.sh`, test della dashboard, build e audit,
semgrep, gitleaks su tutta la storia. Le controprove: con il codice precedente i nuovi test del
replay falliscono, e la scansione completa ha trovato un valore di prova in `dashboard.sh`, che
ho tolto prima di questo commit.

## Prima di unire

- In un laboratorio già esistente il ruolo `api_ro` non c'è, perché si crea solo al primo avvio
  del database eventi. Va ricreato il volume `events-data`, oppure creato il ruolo a mano con lo
  stesso script.
- Restano ad Arianna: i contenuti della relazione, le slide `.pptx` da 10 minuti, il video
  della demo, il link al repository in un `.txt` e lo ZIP finale.
- La dashboard e l'API non sono ancora nella prova di isolamento del file principale: sono in un
  file a parte e hanno la loro prova (`dashboard.sh`).

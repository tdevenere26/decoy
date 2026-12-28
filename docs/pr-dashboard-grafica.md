# Dashboard: percorso dell'attaccante e testi leggibili

Cambia `dashboard/` e, per l'ordine del percorso, l'orario nel log di Gitea (ultimo punto).

- **Allarmi** (ora è la pagina iniziale): l'ultimo attacco è in primo piano, con una frase che lo
  riassume e il disegno del percorso da un'esca all'altra. Sotto ogni punto c'è l'azione vera
  ("esegue `cat /opt/backup/backup.conf`"); un esagono segna l'uso di un honeytoken. Se l'attaccante è
  arrivato a un'esca passando da un'altra, lo dice. Gli altri attacchi sono in elenco e si aprono.
- **Rivedi l'attacco** ridisegna il percorso tappa per tappa. Un allarme che arriva a pagina aperta si
  disegna da solo, una volta (non con l'opzione "riduci movimento" del sistema).
- Icone per le quattro esche, nello stesso ordine in tutte le pagine; logo in `docs/logo/`.
- **Eventi**: descrizioni in italiano, comandi e risposte leggibili, filtro per esca, replay della
  sessione in una finestra. I dati completi restano disponibili sotto ogni evento.
- **Esche**: riunisce le vecchie pagine Trappole e Riepilogo (RF32).
- Orari nell'ora del computer, non più in UTC. Se il laboratorio
  non risponde la pagina lo dice entro pochi secondi.
- Il testo degli attaccanti resta testo (RS2), con test dedicati.
- Nuova dipendenza: carattere Archivo (licenza OFL), incluso nell'immagine.
- **Ordine del percorso:** Gitea scriveva l'ora senza millisecondi, quindi i suoi eventi finivano prima
  di quelli delle altre esche nello stesso secondo (nella catena C il percorso sembrava tornare
  sull'esca SSH). Ora `access.log` ha i millisecondi e `GitAdapter` li legge; le righe già scritte
  senza millisecondi restano valide.

## Come provarla
1. `docker compose -f docker-compose.yml -f compose.dashboard.yml up -d --build`
2. `docker compose --profile tools run --rm -T orchestrator run /scenarios/D-pivot.yaml`
3. Aprire http://127.0.0.1:3000: dopo circa 10 secondi compare l'allarme.

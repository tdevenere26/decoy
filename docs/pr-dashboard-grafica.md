# Dashboard: percorso dell'attaccante e testi leggibili

Cambia solo `dashboard/`: esche, collettore, API e database restano uguali.

- **Allarmi** (ora è la pagina iniziale): ogni attacco ha un titolo con l'indirizzo, una frase che lo
  riassume e il disegno del percorso da un'esca all'altra, con un esagono dove è stato usato un
  honeytoken. Se l'attaccante è arrivato a un'esca passando da un'altra, lo dice.
- Un allarme che arriva mentre la pagina è aperta si disegna da solo, una volta.
- **Eventi**: descrizioni in italiano, comandi e risposte leggibili, filtro per esca, replay della
  sessione in una finestra. I dati completi restano disponibili sotto ogni evento.
- **Esche**: riunisce le vecchie pagine Trappole e Riepilogo (RF32).
- Orari nell'ora del computer, non più in UTC. Messaggi chiari quando l'API o l'accesso non vanno.
- Il testo degli attaccanti resta testo (RS2), con test dedicati.
- Nuova dipendenza: carattere Archivo (licenza OFL), incluso nell'immagine.

## Come provarla
1. `docker compose -f docker-compose.yml -f compose.dashboard.yml up -d --build dashboard`
2. `docker compose --profile tools run --rm -T orchestrator run /scenarios/D-pivot.yaml`
3. Aprire http://127.0.0.1:3000: dopo circa 10 secondi compare l'allarme.

# dashboard
React + Vite + TypeScript.
Responsabile: Arianna.

| Pagina | Che cosa mostra |
|---|---|
| Allarmi | l'ultimo attacco in primo piano: chi, quali esche ha attraversato, che cosa ha fatto, honeytoken e tecniche ATT&CK. Sotto, gli altri attacchi, da aprire |
| Eventi | ogni fatto segnalato dalle esche, in tempo reale (SSE, con rilettura ogni 2,5 secondi) |
| Esche | stato, numero di interazioni e tecniche più viste per ogni esca (RF32) |
| Honeytoken | dove è piazzato ogni token; il valore non viene mai mostrato |

Nel disegno del percorso ogni riga è un'esca e ogni punto un'azione, in ordine di tempo; l'esagono
segna l'uso di un honeytoken. Per restare leggibile il disegno non ripete ogni evento: azioni uguali
di seguito sono una tappa sola, e mancano le risposte delle esche, le chiusure di sessione e i nuovi
accessi dello stesso utente. "Mostra gli eventi" li elenca tutti. "Rivedi l'attacco" ridisegna il
percorso tappa per tappa; quando il percorso è più largo della finestra, i pulsanti sotto il disegno
dicono quante azioni restano fuori a sinistra e a destra. Un allarme che arriva a pagina aperta lo fa da solo. Gli orari sono quelli
del computer da cui si guarda.

In alto a destra "In ascolto" compare solo se tutte le esche danno segnale; altrimenti si legge quante
sono ferme (RF12). Nella registrazione SSH, CMD è il comando inviato insieme alla connessione, IN ciò
che l'attaccante digita, OUT la risposta dell'esca.

Colori: magenta per il percorso dell'attaccante e per ciò che non funziona, miele solo per gli honeytoken e il marchio.
Logo per relazione e presentazione: `docs/logo/`.

Il testo che arriva dagli attaccanti si mostra sempre come testo, mai come HTML (RS2). Il carattere
Source Serif 4 (licenza OFL) è dentro l'immagine: la pagina non scarica niente da Internet.

`npm test` esegue i test, `npm run build` prepara la pagina.

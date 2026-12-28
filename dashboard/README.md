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
percorso tappa per tappa; un allarme che arriva a pagina aperta lo fa da solo. Gli orari sono quelli
del computer da cui si guarda.

Colori: magenta solo per il percorso dell'attaccante, miele solo per gli honeytoken e il marchio.
Logo per relazione e presentazione: `docs/logo/`.

Il testo che arriva dagli attaccanti si mostra sempre come testo, mai come HTML (RS2). Il carattere
Source Serif 4 (licenza OFL) è dentro l'immagine: la pagina non scarica niente da Internet.

`npm test` esegue i test, `npm run build` prepara la pagina.

# dashboard
React + Vite + TypeScript.
Responsabile: Arianna.

| Pagina | Che cosa mostra |
|---|---|
| Allarmi | per ogni attacco: chi, quali esche ha attraversato, honeytoken usati, tecniche ATT&CK ed eventi collegati |
| Eventi | ogni fatto segnalato dalle esche, in tempo reale (SSE, con rilettura ogni 2,5 secondi) |
| Esche | stato, numero di interazioni e tecniche più viste per ogni esca (RF32) |
| Honeytoken | dove è piazzato ogni token; il valore non viene mai mostrato |

Nel disegno del percorso ogni riga è un'esca e ogni punto un'azione, in ordine di tempo; l'esagono
segna l'uso di un honeytoken. Gli orari sono quelli del computer da cui si guarda.

Il testo che arriva dagli attaccanti si mostra sempre come testo, mai come HTML (RS2). Il carattere
Archivo (licenza OFL) è dentro l'immagine: la pagina non scarica niente da Internet.

`npm test` esegue i test, `npm run build` prepara la pagina.

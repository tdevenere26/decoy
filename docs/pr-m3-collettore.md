## Collettore: attribuzione, falsi allarmi, integrità, honeytoken

### Cosa cambia
- **Attribuzione (RF11):** l'uso di un honeytoken va a chi lo ha letto, non all'ultimo visitatore
  dell'esca. Se non si può stabilire, non si attribuisce a nessuno di loro.
- **Lettura di un honeytoken (RF10):** nuovo segno `honeytoken_read` con tecnica T1552.001; apre un
  allarme. Vale anche per la riga digitata nella shell, quando il proxy la invia (RF31).
- **Falsi allarmi (RNF6):** un cognome come «D'Amico» non è più una SQL injection.
- **Eventi in ritardo:** stesso risultato dell'ordine giusto. La correlazione di 6000 login falliti
  richiede circa 2 secondi (prima il tempo cresceva col quadrato degli eventi).
- **Gitea:** un push è un tentativo, non un accesso riuscito; le richieste interne non sono eventi.
- **Honeytoken (RF6, RS8):** API per crearli, elencarli e revocarli, con i link.
- **Integrità (RS6) e conservazione (RS15):** catena SHA-256, ancore nel volume `anchors`, comando
  `verifica`, cancellazione solo per segmenti ancorati (spenta di base).
- **RS17:** il log del collettore non ripete il contenuto delle righe respinte.
- **RF2:** un tipo di trappola nuovo non richiede di cambiare schema SQL né schema evento.
- **RNF5:** soglia per sorgente con risposta 429.

### File condivisi
`docker-compose.yml` (volume `anchors` e due variabili del collettore), `.env.example`
(`COLLECTOR_ADMIN_TOKEN`, `EVENTS_RETENTION`), `tests/isolation/check.sh` (una riga: il collettore
monta `anchors`).

### Prove
- `./mvnw -pl common,collector -am verify`: 25 + 205 test.
- `tests/collector/integrita.sh`: scoperti evento modificato, evento tolto dal mezzo, coda tagliata.
- `tests/collector/carico.sh`: 6000 eventi salvati su 6000, circa 290 al secondo; con Fluent Bit vero
  8000 righe su 8000, con diverse risposte 429.
- `tests/collector/compose.sh`, `tests/collector/db-schema.sh`, `tests/e2e/correlazione.sh`.

### Limiti
- La lettura si riconosce solo se il percorso è scritto per intero (`cd` e poi `cat backup.conf` no).
- Un taglio degli eventi arrivati dopo l'ultima ancora (al massimo 30 secondi) non si scopre.
- Creare un token non lo scrive nell'esca: va messo a mano nel posto indicato.
- Da un'esca all'altra senza honeytoken l'evento ha l'IP dell'esca e apre un allarme separato.

### Per chi ha già il laboratorio
Nessun volume da cancellare: il collettore aggiorna lo schema all'avvio e calcola le impronte degli
eventi già presenti. Ricostruire le immagini: `docker compose build collector`.

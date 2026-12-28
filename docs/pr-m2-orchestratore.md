## Cosa cambia

Le catene di attacco ora si **verificano**: dopo ogni catena gli allarmi rilevati si confrontano con
quelli attesi, e la CI è rossa se non coincidono (RF14, RF15, RF18). Prima bastava che gli step
terminassero.

1. **Confronto atteso/rilevato.** `run` scrive su stdout i dati dell'esecuzione (run_id, orari, esito
   di ogni step). Il comando nuovo `compare` legge gli allarmi e scrive il report JSON; esce con 3 se
   le coppie tecnica/esca non sono esattamente quelle attese, se un attacco non apre un solo allarme a
   nome del runner, se la catena benigna ne apre uno o se dal runner non è arrivato nessun evento.
2. **`tests/e2e/chains.sh`.** Avvia anche Gitea, collettore, database eventi e Fluent Bit; per ogni
   catena aspetta che gli eventi siano arrivati ed esaminati dalla correlazione, confronta, salva
   `target/e2e/<catena>.json` e ripristina le esche con `scripts/reset-esche.sh`.
3. **Un indirizzo per catena (RF20, RF21).** `tests/e2e/compose.chains.yaml` fissa la sottorete di
   `decoy-net` (10.89.32.0/24) e l'indirizzo del runner; la rete resta interna e isolata.
4. **Catene.** A dal ramo `roberta/catena-a`, più B (SSH), C (pipeline), D (pivot) ed E
   (esfiltrazione). La catena benigna ora comprende documenti e logout. Le correzioni di
   `roberta/blocco2` erano già su `main`.
5. **Runner.**
   - HTTP: una scadenza sola per intestazioni e corpo, corpo al massimo 1 MiB.
   - Nei log e nei messaggi d'errore ci sono i nomi delle variabili, mai i valori.
   - run_id di 20 caratteri, quanti ne accetta il database.
   - Ordine dei parametri conservato, variabili codificate nel percorso HTTP, nome del database
     controllato dallo schema.
   - Un'eccezione non prevista è il fallimento dello step (codice 1), non un crash.
   - SSH con la sola password. Prima il client offriva le chiavi di `~/.ssh` e seguiva
     `~/.ssh/config`, dove un `HostName` portava la catena fuori da `allowed_targets`.
6. **CI.** `runner-confinato.sh` gira in `e2e.yml` prima delle catene e controlla anche la
   configurazione con gli indirizzi fissi. Tempo massimo del job da 20 a 40 minuti.

## Prove

Il 28/12/2026, Linux, Docker 29.10.2, Compose 5.8.1, immagini già costruite (`SKIP_BUILD=1`).

| Prova | Esito |
|---|---|
| `mvn -B verify`, tutti i moduli | 398 test, 0 falliti (orchestratore: 91, prima 46) |
| `tests/e2e/runner-confinato.sh` | 9 OK, uscita 0 |
| `tests/e2e/chains.sh`, 8 catene, con il collettore di `m3/collettore` | 8 su 8 OK, uscita 0 |
| `tests/isolation/check.sh`, `tests/hardening/check.sh`, `tests/e2e/raccolta-eventi.sh`, `tests/e2e/correlazione.sh` | uscita 0 |
| `shellcheck --severity=warning` sui due script | nessun avviso |
| sintassi e parti sensibili di `chains.sh` con bash 3.2.57 | OK |

Tutte le catene danno esattamente gli allarmi attesi e la benigna nessuno. In D ed E il database vede
l'indirizzo dell'esca SSH, ma l'allarme è uno solo e a nome del runner. Con il collettore precedente
6 catene su 8 erano rosse, perché la lettura di un honeytoken (T1552.001) non era rilevata.

Controprova: con un `expected` sbagliato in A-web e in benigna, che erano verdi, `chains.sh` esce con
1 e indica le coppie sbagliate. Le otto password usate dalle catene non compaiono nei log né nei report.

## Da sapere prima di unire

- **Va unita dopo la PR del collettore** (`m3/collettore`): questo ramo la contiene già, quindi fino ad
  allora la PR ne mostra anche i commit.
- **RF19**: la catena C legge il segreto dalla cronologia del repository. Non esegue una pipeline,
  perché nel Gitea esca le Actions sono spente.
- `chain_run_id` resta vuoto negli eventi: le esche non conoscono il run_id. Il legame tra esecuzione
  e allarmi è dato da indirizzo e orario.
- Per lo step `db` il tempo massimo vale separatamente per connessione e query.
- `chains.sh` non è stato eseguito su un Mac, né `e2e.yml` su GitHub: da controllare nella PR.

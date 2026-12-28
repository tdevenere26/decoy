## Cosa cambia

Tre correzioni dell'area M1 emerse dall'audit del 27/12, con le prove che le dimostrano, e la parte
M1 della relazione.

1. **Gitea esca (T1).** La preparazione dell'esca usa una copia di `app.ini` con
   `HTTP_ADDR = 127.0.0.1` e i log in una cartella temporanea. Prima il Gitea temporaneo ascoltava
   su tutte le interfacce, perché le variabili `GITEA__` date al solo `gitea web` vengono ignorate,
   e scriveva nei log dell'esca, che per questo venivano svuotati a ogni avvio. Con un riavvio, una
   ricreazione o `reset-esche.sh` si perdevano così le righe non ancora raccolte. Ora i log
   vengono solo creati se mancano.
2. **Proxy SSH fuori da `mgmt-net` (T2).** Il proxy non usa la rete di gestione: scrive gli eventi
   sul volume `ssh-logs`. Prima da lì raggiungeva il collettore per nome e per IP. Il controllo
   positivo verso `mgmt-canary` ora si fa da un container temporaneo su `mgmt-net`.
3. **Isolamento della raccolta (T3).** `tests/isolation/check.sh` avvia collettore, database
   eventi e Fluent Bit. Prima verifica che rispondano a chi è autorizzato, poi che esche, proxy e
   attaccante non li raggiungano per nome né per IP. Aggiunge `events-net` tra le reti senza
   indirizzo dell'host e confronta reti e volumi di ogni servizio con quelli previsti, sia nella
   configurazione effettiva sia nei container avviati.

Altro:
- `ssh-recording.sh`: il root nell'esca non deve vedere nemmeno il volume degli eventi del proxy.
- `isolation.yml` costruisce anche collettore, database eventi e Fluent Bit.
- `docs/m1-teodora-consegna.md`: testo dei capitoli 4–7, due slide e scaletta della demo.

## Prove

Su `ecd8b81` (base `c6ba0e8`), Linux con Docker 29.10.2, il 28/12/2026. Tutte con uscita 0:

| Prova | Esito |
|---|---|
| `./mvnw -B -pl ssh-proxy,traps/web-panel -am verify` | 33 + 33 test, 0 falliti |
| `tests/e2e/ssh-recording.sh` | 9 OK |
| `tests/e2e/ssh-honeytoken.sh` | 7 OK |
| `tests/e2e/web-db.sh` | 13 OK |
| `tests/e2e/git-pipeline.sh` | 12 OK |
| `tests/e2e/raccolta-eventi.sh` | 19 OK |
| `tests/isolation/check.sh` | 187 OK, 0 FAIL |
| `tests/hardening/check.sh` | 13 OK |

Controprove: con l'`entrypoint.sh` di `c6ba0e8`, `git-pipeline.sh` fallisce al passo 10 (log
svuotato). Con il proxy di nuovo su `mgmt-net`, `check.sh` fallisce con 8 FAIL.

## Da sapere prima di unire

- `check.sh` fallisce se trova nel `docker-compose.yml` un servizio non previsto. Quando API e
  dashboard entreranno nel file principale, reti e volumi vanno aggiunti alla tabella della prova,
  dopo averli decisi insieme (M4).
- La prova di isolamento ora richiede le immagini di collettore, database eventi e Fluent Bit, più
  `python3` sul computer.
- Le esecuzioni su GitHub Actions di questo ramo vanno controllate nella PR.

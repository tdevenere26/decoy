## Chiusura M4: A5, ruolo api_ro su un laboratorio esistente, API e dashboard nella prova di isolamento

Gli ultimi tre punti aperti del codice di Arianna.

### 1. A5, job `dipendenze`: perché è fallito

L'audit chiedeva di distinguere un errore di integrazione da una vulnerabilità. Il 28/12 il job è
fallito perché NVD ha risposto 524 durante lo scaricamento del database, e solo leggendo il log si
capiva che non c'era nessuna vulnerabilità. Ora:

- il passo "Motivo del fallimento" scrive nell'annotazione del job e nel riepilogo
  "Errore di integrazione (NVD)" oppure "Vulnerabilità (CVSS >= 7)";
- il report `dependency-check-report.html` e il log si scaricano come artefatto `dependency-check`
  (prova per RNF4);
- il database NVD si conserva in cache (`actions/cache` v6.1.0, fissato per commit): si scaricano
  solo gli aggiornamenti, non tutte le circa 450.000 voci a ogni esecuzione.

### 2. Ruolo `api_ro` anche su un database eventi già esistente

Prima il ruolo si creava solo al primo avvio del database eventi (volume vuoto): in un laboratorio
avviato prima della dashboard l'API rispondeva 500. Ora `collector/db/ruoli/api-ro.sh` è ripetibile
(crea il ruolo se manca, riallinea password, limite di connessioni e permessi) e lo esegue il
servizio una tantum `api-db-role`, prima dell'API, a ogni avvio. Così vale anche una nuova
`API_DB_PASSWORD` nel `.env`.

`collector/db/Dockerfile`: lo script va in `/usr/local/bin` invece che in
`/docker-entrypoint-initdb.d` (piccola modifica nel modulo di Libera).

### 3. API e dashboard nella prova di isolamento

`tests/isolation/check.sh` avvia anche `compose.dashboard.yml` e controlla:

- reti e volumi di `api`, `dashboard` e `api-db-role` nella tabella dei confini;
- che da esche, proxy e attaccante API e dashboard non si raggiungano né per nome né per indirizzo
  (`events-net`, `api-net`, `ui-net`);
- che da `api-net` non si arrivi a database eventi, collettore e canary di gestione;
- che l'host non abbia indirizzi su `api-net` e che la porta della dashboard sia solo su 127.0.0.1.

`tests/e2e/dashboard.sh` entra nel job e2e di `isolation.yml` (prima era solo una prova a mano) e
fa partire il database eventi prima della dashboard, come un laboratorio già esistente.

### Prove

- `dashboard.sh`: 8 OK. La controprova sul codice di `main` fallisce: l'API risponde 500 su un
  database creato prima della dashboard
- `isolation/check.sh`: 271 controlli, 0 FAIL (prima 187)
- `raccolta-eventi.sh` e `hardening/check.sh` verdi (cambia l'immagine del database eventi)
- `tests/collector/db-schema.sh` e `tests/collector/compose.sh` verdi. Il primo monta
  `collector/db` come cartella di primo avvio: per questo lo script del ruolo sta in
  `collector/db/ruoli/`, che PostgreSQL non esegue da solo
- shellcheck pulito sui file nuovi

### Nota sulla prova della password

Dentro il container del database `127.0.0.1` è "trust" (immagine ufficiale di PostgreSQL): lì la
password non viene controllata. `dashboard.sh` prova password vecchia e nuova dalla rete, come
l'API.

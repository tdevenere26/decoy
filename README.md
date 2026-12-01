# Decoy

Sistema di deception per il rilevamento delle intrusioni (Ingegneria del Software, Politecnico di Bari, A.A. 2026/2027).

## Requisiti
- Docker Desktop (con Compose v2)
- Java 21 (Eclipse Temurin)
- Git

Maven non va installato: si usa il wrapper `./mvnw`.

## Prima di partire: il file `.env`
```bash
cp .env.example .env    # la prima volta; poi cambia le password
```
Il file `.env` non va su Git. **Dopo ogni `git pull` confronta il tuo `.env` con `.env.example`**:
se sono comparse variabili nuove (per esempio quelle del database esca), aggiungile, altrimenti
`docker compose` si ferma con il messaggio "copia .env.example in .env".

`./mvnw verify` ha bisogno di Docker acceso: i test del pannello web avviano un PostgreSQL vero.
Con Docker spento i test **falliscono** (non vengono saltati): è voluto, così un `BUILD SUCCESS`
vuol dire sempre che i test sono stati eseguiti davvero.

## Comandi principali
```bash
./mvnw verify                          # compila e lancia i test Java (serve Docker acceso)
docker compose up -d --build           # avvia esche e servizi
bash tests/e2e/ssh-recording.sh        # prova end-to-end della registrazione SSH
bash tests/e2e/web-db.sh               # prova end-to-end pannello web e database esca
bash tests/e2e/git-pipeline.sh         # prova end-to-end Gitea esca e honeytoken HT-02
bash tests/isolation/check.sh          # prova di confinamento delle esche
bash tests/hardening/check.sh          # privilegi, limiti di risorse, ripristino
bash scripts/reset-esche.sh            # ripristino delle esche dopo una catena d'attacco
docker compose down -v                 # spegne tutto e cancella i volumi
```

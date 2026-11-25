# Decoy

Sistema di deception per il rilevamento delle intrusioni (Ingegneria del Software, Politecnico di Bari, A.A. 2026/2027).

## Requisiti
- Docker Desktop (con Compose v2)
- Java 21 (Eclipse Temurin)
- Git

Maven non va installato: si usa il wrapper `./mvnw`.

## Comandi principali
```bash
./mvnw verify                          # compila e lancia i test Java
docker compose up -d --build           # avvia esche e servizi
bash tests/e2e/ssh-recording.sh        # prova end-to-end della registrazione SSH
bash tests/isolation/check.sh          # prova di confinamento delle esche
docker compose down -v                 # spegne tutto e cancella i volumi
```

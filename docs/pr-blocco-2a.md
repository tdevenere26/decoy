## Blocco 2a — pannello web esca e database esca (Membro 1)

Passo 4 (pannello web con SQL injection e path traversal **voluti**) e la parte database del passo 7.

### Cosa contiene
- `traps/web-panel`: pannello "Gestionale interno" (Spring Boot + Thymeleaf). SQL injection nella ricerca clienti e path traversal nel download documenti: sono **vulnerabilità volute**, solo in questa esca. Il login usa query parametrizzate.
- `traps/db`: PostgreSQL 17 esca (`db-prod.internal`) con soli dati finti. Ruoli con privilegi minimi: `panel_app` solo SELECT, `backup` (honeytoken HT-01) solo lettura, al massimo 3 connessioni; il superuser non entra dalla rete.
- `docker-compose.yml`: servizi `db-trap` e `web-panel` su `decoy-net` (rete interna), con limiti di CPU, RAM e processi.
- Test: 31 test Java del pannello contro un PostgreSQL vero (Testcontainers), `tests/e2e/web-db.sh` (catena d'attacco completa, 11 passi), `tests/isolation/check.sh` esteso alle nuove esche; `tests/isolation/report.md` aggiornato (prova completa, tutto OK).
- Tre revisioni indipendenti: ogni problema trovato è corretto con un test che prima falliva.

### Cosa cambia per voi
- **`.env`**: ci sono tre variabili nuove (`DB_SUPERUSER_PASSWORD`, `PANEL_DB_PASSWORD`, `HT01_DB_PASSWORD`). Dopo il merge confrontate il vostro `.env` con `.env.example`, altrimenti `docker compose` si ferma con "copia .env.example in .env".
- **`./mvnw verify` richiede Docker acceso**: con Docker spento i test del pannello falliscono (non vengono saltati, di proposito).
- **`pom.xml` padre**: aggiunto il modulo `traps/web-panel`; l'opzione `-parameters` del compilatore vale per tutti i moduli (innocua); versione di `spring-boot-maven-plugin` in `pluginManagement`.
- `traps/db/initdb/01-schema.sql` è il database **esca**: non c'entra con `collector/db/01_schema.sql` (il database degli eventi di Libera).

### Da allineare
- Formato degli eventi provvisorio (`TrapEvent` / `EventLog`): va allineato a `schemas/event.schema.json` di Libera quando sarà definitivo.
- HT-01 per ora arriva da una variabile d'ambiente; poi dal catalogo honeytoken.

🤖 Generated with [Claude Code](https://claude.com/claude-code)

https://claude.ai/code/session_01KCevemuv1hAqsNbiatYmpo

## Fix: cache di Maven condivisa tra build parallele

Dopo il merge della #9, il job `hardening` su `main` è fallito prima delle prove, mentre costruiva l'immagine del pannello: `./mvnw … package` è uscito con `exit code: 127`. Sulla PR, con lo stesso codice, era passato. Nella stessa esecuzione il job `e2e` aveva costruito la stessa immagine senza problemi.

### La causa (dedotta dal codice del Maven wrapper)
1. In `mvnw`, l'unica istruzione che può dare 127 è `exec "$MAVEN_HOME/bin/mvn"`. Gli altri comandi esterni, se falliscono, escono con codice 1. Verificato: quando un `exec` fallisce, `sh` esce subito con 127, prima di arrivare al `|| die`.
2. Quindi la build ha trovato la cartella `MAVEN_HOME` già presente ma senza `bin/mvn`, cioè copiata a metà.
3. Su un runner nuovo la cache è vuota. L'unico che può lasciarla copiata a metà è un'altra build in corso nello stesso momento. I tre Dockerfile Java usano la stessa cache (`--mount=type=cache,target=/root/.m2`), che per impostazione predefinita è condivisa, e Compose li costruisce in parallelo. In più il wrapper scarica Maven in `/tmp` e poi lo copia nella cache: sono due file system diversi, quindi la copia non è istantanea.

Non sono riuscita a riprodurre l'errore: 4 build parallele da zero e 8 avvii simultanei del wrapper sono tutti riusciti, perché dipende dai tempi.

### Cosa cambia
- **I tre Dockerfile Java** (`ssh-proxy`, `traps/web-panel`, `orchestrator`) hanno ora `--mount=type=cache,target=/root/.m2,sharing=locked`: una build alla volta usa la cache. Nel log si vede che le tre build Maven si danno il turno.
- **`isolation.yml`**:
  - nei job `hardening` ed `e2e` le immagini si costruiscono in un passo a sé, con il log completo (`--progress plain`), e gli script partono con `SKIP_BUILD=1`. Prima la costruzione avveniva dentro gli script con `-q`, che nasconde il messaggio d'errore vero: se il problema tornasse, ora si vedrebbe;
  - nel job `e2e` le prove partono solo se la costruzione è riuscita;
  - il filtro dei percorsi copre ora tutto `orchestrator/**`, perché l'hardening costruisce e controlla anche l'orchestratore.

### Per Roberta
Ho cambiato una riga del tuo `orchestrator/Dockerfile`, quella della cache (`sharing=locked`), più il commento che la spiega. Il blocco serve solo se lo hanno tutte e tre le build: se una sola resta senza, può ancora scrivere nella cache mentre un'altra la sta usando.

### Prove
- **Simulazione completa di `isolation.yml` da zero** (immagini e cache cancellate): tutti i job passano. Hardening 13 OK; e2e 9, 12, 11 e 7 OK; confinamento PASS.
- **Build parallele ripetute con la correzione:** 4 su 4 riuscite.
- **`chains.sh`:** `esempio.yaml | OK`.

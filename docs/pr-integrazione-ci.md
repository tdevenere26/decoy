## Cosa cambia

Integra il ramo `arianna/base` di Arianna (API, dashboard, modello della relazione: i suoi commit
restano a suo nome) e corregge i tre job di `ci.yml` che fallivano su `main`. Fatto con l'accordo
di Arianna.

| Job | Errore su `main` | Correzione |
|---|---|---|
| `dashboard` | `ENOENT ... dashboard/package.json` | dashboard di `arianna/base`; `tsconfing.json` → `tsconfig.json`; vitest 5.1.2; primo test (`Replay.test.tsx`); `package-lock.json` |
| `dipendenze` | `Could not find the selected project in the reactor: api` | `<module>api</module>` nel pom padre; chiave NVD letta da `NVD_API_KEY` (`-DnvdApiKeyEnvironmentVariable`); analizzatore Sonatype OSS Index spento (`-DossindexAnalyzerEnabled=false`): senza account risponde 401 e l'analisi fallisce (visto nella prima esecuzione di questa PR) |
| `segreti` | `Resource not accessible by integration`, 403 | `pull-requests: read` solo per il job `segreti` |

In più `StreamController` (`/api/stream`, SSE), che la dashboard già usa e che il test
`eventoArrivaInPush` richiedeva; `node_modules` e `dist` della dashboard esclusi da Git.

## Prove (in locale, 28/12/2026)

- `./mvnw -B verify`: BUILD SUCCESS, 6 moduli (18, 55, 33, 33, 45, 5 test, 0 falliti), copertura
  dell'API sopra la soglia.
- `./mvnw -DskipTests -pl common,collector,ssh-proxy,orchestrator,api -am package`: riuscito.
- dashboard: `npm install`, `npm test` (1 test), `npm run build`, `npm audit --audit-level=high`
  (0 vulnerabilità), con Node 22 (la CI usa Node 26).
- semgrep con le regole del job: 0 risultati; gitleaks 8.24.3 su tutta la storia con
  `.gitleaks.toml`: nessun segreto.
- Dependency-Check non eseguito in locale: serve la chiave NVD.

## Prima di unire

- Creare il segreto `NVD_API_KEY` in Settings → Secrets and variables → Actions.
- Non risolti qui (restano ad Arianna): nome di `compose.dashboard,yml`, variabili dell'API in
  `.env.example`, ruolo di sola lettura per l'API, reti di API e dashboard, sanitizzatore del
  replay, JaCoCo negli altri moduli, `docs/main.tex` che include sezioni non ancora presenti.

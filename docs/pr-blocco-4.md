## Blocco 4 — CI di confinamento, hardening ed e2e (Membro 1)

Finora su GitHub girava solo `e2e.yml` (catene di Roberta): i test di confinamento, hardening, esca SSH, pannello/database e Gitea si lanciavano solo a mano. Questo blocco li porta in CI, in un file a parte, e corregge quello che è emerso facendoli girare su Linux.

### Cosa contiene
- **`.github/workflows/isolation.yml`**, con quattro job:
  - `shellcheck` (solo avvisi veri);
  - `confinamento`: progetto `decoy-ci-iso`, sottorete `10.89.6.0/29`, il report si scarica dagli artifact;
  - `hardening`;
  - `e2e`: `ssh-recording.sh`, `web-db.sh` e `git-pipeline.sh`.

  Il workflow ha permessi di sola lettura e usa le stesse action, fissate per hash, di `e2e.yml`. Gira per ogni commit di `main`; nelle pull request solo se cambiano esche, compose, Maven o test. Si può anche lanciare a mano. Non tocca `e2e.yml`.
- **Reti `isolated`** (`docker-compose.yml`): eseguita su Linux, la prova di confinamento ha trovato un percorso aperto. Con il solo `internal: true` l'host ha l'indirizzo `.1` di ogni rete, e le esche e l'attaccante raggiungevano un servizio dell'host in ascolto su `0.0.0.0` (5 FAIL). Sul Mac non si vedeva, perché lì l'host dei container è la macchina virtuale di Docker Desktop. Le tre reti ora hanno anche `gateway_mode_ipv4: isolated` ed `enable_ipv6: false`. **Serve Docker Engine 28 o successivo.**
- **Rete `ui-net`** per la dashboard di Arianna: non interna, perché da lì la dashboard pubblica la sua porta. Non ha subnet fissa: con una subnet fissa, due progetti Compose avviati insieme si bloccano a vicenda (provato: "Pool overlaps"). Finché nessun servizio la usa, Compose non la crea; la collega Arianna nella sua PR.
- **Prova di confinamento più severa**:
  - per ogni rete controlla il modo `isolated` e l'assenza di un indirizzo dell'host; se non riesce a leggere la rete, la prova non vale;
  - controlla che nessun container abbia una rotta di default;
  - su Linux prova ogni indirizzo della macchina, con un controllo positivo;
  - attende anche Gitea prima di cominciare;
  - il report si scrive sempre, anche quando la prova si interrompe.
- **`reset-esche.sh`**:
  - ricrea le esche che esistono nel progetto, anche quelle cadute durante la catena;
  - quelle mai avviate restano spente;
  - se nel progetto non c'è nessuna esca, esce con un errore: di solito vuol dire progetto sbagliato.
- **`git-pipeline.sh`**: la riga "esca Git pronta" esce 0,6 s prima che Gitea apra la porta, e a freddo il test falliva a caso. Ora aspetta che Gitea risponda davvero, contando solo l'ultimo avvio.

### Cosa cambia per voi
- **Una volta sola, dopo il pull:** `docker compose down` (senza `-v`) e poi `docker compose up -d`. Altrimenti le reti vengono ricreate sotto i container già avviati e il proxy non raggiunge più la rete di gestione: l'ho verificato.
- **Roberta:**
  - per usare `reset-esche.sh` dentro `chains.sh` serve sempre `COMPOSE_PROJECT_NAME=decoy-chains`. Se il progetto è sbagliato, ora lo script esce con codice 1 invece di non fare niente;
  - se aspetti Gitea, non basta la riga "esca Git pronta": serve una richiesta a `/api/healthz` che risponda 200.

### Prove
Le prove sono state eseguite su Docker Linux (29.9.3), come sui runner di GitHub, con immagini e cache cancellate prima di ogni giro.
- **Simulazione della CI:** passano tutti e quattro i job (confinamento: 105 righe OK).
- **Prove di mutazione:** ogni correzione ha un test che fallisce senza di essa:
  - senza `isolated` il confinamento dà 9 FAIL;
  - con il reset di prima l'hardening fallisce;
  - con un reset che guarda solo le esche accese l'hardening fallisce.
- **`chains.sh` di Roberta:** `esempio.yaml | OK`.
- **`git-pipeline.sh`:** passato tre volte di fila dopo la correzione.
- **shellcheck:** nessun avviso, sia con la 0.9.0 (quella dei runner) sia con la 0.11.
- **Revisione indipendente:** ha trovato 14 punti, tutti verificati e corretti. Sono elencati nella guida del blocco.
- **Sul Mac (Docker Desktop):** ripetute la prova di confinamento (il report nel repository è stato rigenerato), l'hardening, gli e2e e le catene.

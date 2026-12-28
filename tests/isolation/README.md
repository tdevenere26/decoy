# Confinamento delle esche (passo 3)

## Percorsi consentiti e negati

| Da | Verso | Consentito? | Perché | Verificato da |
|---|---|---|---|---|
| attaccante (decoy-net) | ssh-proxy come `srv-backup-01:22` | Sì | unico ingresso SSH, registrato | `check.sh` (controllo positivo), e2e |
| attaccante (decoy-net) | ssh-trap:22 direttamente | **No** | sshd ascolta solo su `ssh-backend` | `check.sh`, e2e punto 0 |
| attaccante (decoy-net) | rete `ssh-backend` (nome e IP) | No | rete solo proxy-esca | `check.sh` |
| ssh-trap | ssh-proxy:22 | Sì (effetto collaterale) | stesse reti; il proxy rifiuta forwarding e subsystem | `check.sh` |
| ssh-proxy | ssh-trap su `ssh-backend`:22 | Sì | inoltro delle sessioni | `check.sh` (controllo positivo), e2e |
| ssh-proxy | rete di gestione `mgmt-net` (nome e IP) | **No** | il proxy non si collega al collettore: scrive gli eventi sul volume `ssh-logs`, che Fluent Bit legge | `check.sh` |
| attaccante (decoy-net) | pannello web `intranet.local:80` | Sì | esca web (passo 4) | `check.sh` (controllo positivo), e2e web-db |
| attaccante (decoy-net) | database esca `db-prod.internal:5432` | Sì | esca DB (passo 7) | `check.sh` (controllo positivo), e2e web-db |
| web-panel / db-trap | rete `ssh-backend` | No | rete solo proxy-esca SSH | `check.sh` |
| ssh-trap / web-panel / db-trap / git-trap / attaccante | mgmt-net (nome e IP) | No | separazione delle reti | `check.sh` |
| container temporaneo su `mgmt-net` | mgmt-canary:8080, collector:8080 | Sì | chi è autorizzato sulla rete di gestione | `check.sh` (controlli positivi) |
| container temporaneo su `events-net` | events-db:5432 | Sì | rete solo collettore-database eventi | `check.sh` (controllo positivo) |
| log-shipper | collettore | Sì | invio dei log come eventi (passo 8) | `check.sh` (eventi salvati nel database), e2e raccolta |
| esche / proxy / attaccante | collettore (nome, IP su `mgmt-net` e su `events-net`), database eventi (nome e IP), nome `log-shipper` | No | la raccolta è fuori dalla portata dell'attaccante (RS3, RS7) | `check.sh` |
| ogni servizio | reti e volumi con nome diversi da quelli previsti; un servizio nuovo non previsto | No | il confine di ogni servizio è scritto nella prova e confrontato con la configurazione effettiva e con i volumi montati nei container | `check.sh` |
| ssh-trap / web-panel / db-trap | `/var/run/docker.sock` | No | darebbe il controllo dell'host | `check.sh` |
| ssh-trap (anche root) | volume `recordings`, processo del proxy | No | registrazioni fuori dall'esca | `check.sh`, e2e punto 6 |
| tutte le esche / attaccante | Internet (IP e DNS) | No | RS1 | `check.sh` (sul Mac) |
| tutte le esche / attaccante | host (`host.docker.internal`; su Linux ogni indirizzo della macchina, porte 18080/22/2375/2376) | No | RS7 | `check.sh` (Mac e CI) |
| container temporaneo su `api-net` | api:8080, dashboard:8080 | Sì | rete solo tra dashboard e API (`compose.dashboard.yml`) | `check.sh` (controlli positivi) |
| computer (host) | dashboard su `127.0.0.1:${DASHBOARD_PORT}` | Sì, solo in locale | porta pubblicata solo su 127.0.0.1 (RS4) | `check.sh` (controllo positivo e configurazione), `tests/e2e/dashboard.sh` |
| esche / proxy / attaccante | API e dashboard (nome, IP su `events-net`, `api-net`, `ui-net`) | No | la dashboard è fuori dalla portata dell'attaccante | `check.sh` |
| container temporaneo su `api-net` | database eventi, collettore, canary di gestione | No | dalla rete della dashboard non si arriva a raccolta e gestione | `check.sh` |
| API | database eventi | Sì, come `api_ro` (sola lettura, senza `trap_tokens` né valore degli honeytoken) | lo prepara il servizio una tantum `api-db-role`, anche su un database già esistente | `tests/e2e/dashboard.sh` |
| host | indirizzo sulle reti `decoy-net`, `ssh-backend`, `mgmt-net`, `events-net`, `api-net` | No | reti `isolated`: senza, su Linux i container raggiungono i servizi dell'host in ascolto su 0.0.0.0 | `check.sh` |
| tutti i container del progetto | rotta di default (verso host o Internet) | No | reti `internal` (scopre una rete che smettesse di esserlo) | `check.sh` (con controllo positivo su una rete normale) |
| attaccante via proxy | port forwarding TCP (locale e remoto), sftp | No | il proxy sta su più reti | `ProxyServerTest` |
| attaccante via proxy | agent forwarding, X11 | No | rifiutati per configurazione (`setAgentFactory(null)`, `RejectAllForwardingFilter`) | prova manuale con client OpenSSH durante la revisione |

## Limiti residui da dichiarare

- Il pannello web e il database esca sono sulla stessa rete: il pannello raggiunge il database
  (serve per funzionare) e quindi chi sfruttasse il pannello potrebbe arrivare al database. È voluto:
  è la catena dello scenario, e il ruolo `panel_app` ha solo SELECT.
- Con la password HT-01 l'attaccante entra nel database con `psql` e può azzerare il limite di 30 s
  sulle query (`SET statement_timeout = 0`): per il ruolo `backup` è solo un valore predefinito. Il
  danno lo limitano le 3 connessioni al massimo del ruolo, 100 MB di file temporanei per query
  (`temp_file_limit`, modificabile solo dal superuser) e i limiti di CPU (1), RAM (512 MB) e
  processi (200) del container `db-trap`. Il pannello invece impone i 5 s da sé (lato JDBC).
  Il computer resta protetto, ma l'esca no: con `SET work_mem` alto su 3 connessioni l'attaccante
  può esaurire i 512 MB, PostgreSQL viene riavviato e cadono tutte le connessioni (pannello compreso).
- Il path traversal del pannello legge qualunque file del container, tranne `/proc`, `/sys`, `/app`
  e la cartella degli eventi: questi rivelerebbero che è un'esca, e rispondono 404.
- Un attaccante che diventa root nell'esca può aprire un proprio servizio in ascolto su `decoy-net`:
  da lì in poi il traffico verso quel servizio non passa dal proxy.
- Dentro l'esca, `SSH_CONNECTION` e "Last login from" mostrano l'IP del proxy, non quello dell'attaccante.

## Come si esegue

```bash
docker compose up -d
bash tests/isolation/check.sh       # scrive tests/isolation/report.md
```

In CI (`.github/workflows/isolation.yml`, job `confinamento`) gira su Linux nel progetto
`decoy-ci-iso` con la sottorete `10.89.6.0/29`; il report si scarica dagli artifact dell'esecuzione.

La prova avvia anche collettore, database eventi e Fluent Bit (senza `.env` con valori di prova)
e verifica prima che rispondano a chi è autorizzato: un servizio spento sembrerebbe "bloccato" senza
dimostrare nulla. Fluent Bit non apre porte: per lui la prova è sul nome e sulla configurazione.
La prova serve `python3` sul computer (legge la configurazione effettiva di Compose).

Le reti sono `internal: true` e in più `gateway_mode_ipv4: isolated` (Docker Engine 28 o
successivo). Con il solo `internal`, Docker dà all'host l'indirizzo `.1` di ogni rete e i
container possono raggiungere i servizi dell'host in ascolto su `0.0.0.0`: sul Mac non si vede
(l'host dei container è la macchina virtuale di Docker Desktop), su Linux sì. Lo ha trovato
questa prova eseguita su Linux; con `isolated` l'host non ha nessun indirizzo sulle reti delle
esche. Che i container non abbiano una rotta per uscire, invece, lo garantisce `internal`.
IPv6 è spento in modo esplicito (`enable_ipv6: false`): `isolated` qui vale per IPv4.

`internal: true` da solo non dimostra l'isolamento dall'host: lo script apre una porta sull'host,
verifica che risponda e che un container su una rete normale la raggiunga (controllo positivo),
poi verifica che dall'esca e dall'attaccante non sia raggiungibile. Il report generato va salvato
nel repository come prova, qualunque sia l'esito.
- Hardening (passo 9, `tests/hardening/check.sh`): l'esca SSH ha limiti di CPU, RAM, processi e di
  spazio nelle cartelle temporanee (`/tmp` 64 MB, `/var/tmp` 16 MB). Le home invece stanno sul disco
  del container senza quota, perché Docker Desktop non la supporta: un attaccante può scrivere file
  grandi nella propria home. Il ripristino dopo ogni catena (`scripts/reset-esche.sh`) li cancella.
- Il ripristino va lanciato da FUORI dai container (dal Terminale o dal job della CI): dall'interno
  servirebbe il socket Docker, che nessun servizio può montare. Vale anche per l'orchestratore.
- I log dei container (`docker logs`) non hanno un limite di dimensione: sotto un attacco a forza
  bruta crescono. Il passo 8 li sposterà verso il collettore.
- Gitea esca (blocco 2b): le password di `deploy` e l'honeytoken HT-02 arrivano all'avvio; né
  Gitea né il processo 1 del container le hanno nell'ambiente. L'account `deploy` non può creare
  repository, organizzazioni o pacchetti: il volume dati di Gitea non ha quota, ma l'attaccante
  non ha modo di riempirlo.
- Eventi di Gitea: un clone con password sbagliata lascia due righe da collegare, una in
  `access.log` (indirizzo, stato 401, utente `-`) e una in `gitea.log` (utente, senza indirizzo).
  Il passo 8 dovrà unirle per tempo.

## Utenti dei container (RS12)

| Servizio | Processo principale |
|---|---|
| `web-panel`, `git-trap`, `db-trap`, `ssh-proxy`, `collector`, `events-db`, `api`, `dashboard`, `orchestrator`, `mgmt-canary` | utente non root |
| `ssh-trap` | root **dentro il container**: `sshd` deve diventare l'utente che fa login. Capability ridotte a sette, `no-new-privileges`, limiti di CPU, RAM e processi |
| `log-shipper` | root dentro il container, ma senza nessuna capability e con i log in sola lettura |

RS12 chiede un utente non root **sull'host**. Dipende da come è installato Docker:

- **Docker Desktop (Mac, Windows):** i container girano in una macchina virtuale; il root di un
  container non è mai il root del computer.
- **Linux:** serve la rimappatura degli utenti: `"userns-remap": "default"` in `/etc/docker/daemon.json`, poi
  `sudo systemctl restart docker`. Le immagini e i volumi già presenti restano nella vecchia cartella e
  vanno ricostruiti. È un'impostazione di Docker, non si può scrivere in `docker-compose.yml`.
  **Provato in CI** (job `hardening`): con la rimappatura nessun processo delle esche è root sull'host,
  nemmeno `sshd`, e login, limiti e ripristino funzionano.
- **Linux senza rimappatura:** `tests/hardening/check.sh` lo segnala con `[LIMITE]`. Il root di `ssh-trap` è
  uid 0 anche per l'host, limitato dalle misure della tabella.

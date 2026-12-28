## RF19 e RS12: pipeline eseguita davvero, nessun root sull'host

I due requisiti rimasti parziali nella PR precedente. Va unita dopo quella (`m1/completamento`).

### RF19: la pipeline-esca parte da sola

- Un runner di Gitea Actions (`act_runner` 0.6.1, fissato per digest) gira dentro `git-trap`, come utente
  normale, senza socket Docker e senza reti nuove: parla con Gitea solo su `127.0.0.1`.
- A ogni creazione dell'esca, quindi prima di ogni catena, esegue il workflow `verifica`: scarica il
  repository e controlla `deploy.sh`.
- La catena C ha uno step in più: legge la pagina delle pipeline e fallisce se `verifica #1` non è riuscita.
- Il workflow `deploy`, che usa HT-02, si lancia solo a mano: se partisse da solo sarebbe un uso legittimo
  dell'honeytoken, cioè un allarme falso. L'utente `deploy`, quello dell'attaccante, non lo può lanciare
  né può cambiare i workflow.

### RS12: utente non root sull'host

- Il job `hardening` della CI gira con `userns-remap` attivo e verifica, leggendo `/proc` dell'host, che
  nessun processo delle esche sia root, nemmeno `sshd`.
- Senza rimappatura, su Linux, la prova stampa `[LIMITE]` per `ssh-trap`. Con Docker Desktop i container
  stanno già in una macchina virtuale.
- Come attivarla è in `tests/isolation/README.md`: è un'impostazione di Docker, non di Compose.

### File di altri moduli

- `GitAdapter` (Libera): le richieste da `127.0.0.1` non diventano eventi. Sono di Gitea e del runner, che
  stanno nello stesso container.
- `scenarios/C-pipeline.yaml`, `chains.sh`, `e2e.yml` (Roberta): lo step in più, l'attesa della pipeline e una
  variante della catena C.

# Confinamento delle esche (passo 3)

## Percorsi consentiti e negati

| Da | Verso | Consentito? | Perché | Verificato da |
|---|---|---|---|---|
| attaccante (decoy-net) | ssh-proxy come `srv-backup-01:22` | Sì | unico ingresso SSH, registrato | `check.sh` (controllo positivo), e2e |
| attaccante (decoy-net) | ssh-trap:22 direttamente | **No** | sshd ascolta solo su `ssh-backend` | `check.sh`, e2e punto 0 |
| attaccante (decoy-net) | rete `ssh-backend` (nome e IP) | No | rete solo proxy-esca | `check.sh` |
| ssh-trap | ssh-proxy:22 | Sì (effetto collaterale) | stesse reti; il proxy rifiuta forwarding e subsystem | `check.sh` |
| ssh-proxy | ssh-trap su `ssh-backend`:22 | Sì | inoltro delle sessioni | `check.sh` (controllo positivo), e2e |
| ssh-proxy | mgmt-net (collettore) | Sì | invio eventi (blocco 3) | `check.sh` (controllo positivo) |
| attaccante (decoy-net) | pannello web `intranet.local:80` | Sì | esca web (passo 4) | `check.sh` (controllo positivo), e2e web-db |
| attaccante (decoy-net) | database esca `db-prod.internal:5432` | Sì | esca DB (passo 7) | `check.sh` (controllo positivo), e2e web-db |
| web-panel / db-trap | rete `ssh-backend` | No | rete solo proxy-esca SSH | `check.sh` |
| ssh-trap / web-panel / db-trap / attaccante | mgmt-net (nome e IP) | No | separazione delle reti | `check.sh` |
| ssh-trap / web-panel / db-trap | `/var/run/docker.sock` | No | darebbe il controllo dell'host | `check.sh` |
| ssh-trap (anche root) | volume `recordings`, processo del proxy | No | registrazioni fuori dall'esca | `check.sh`, e2e punto 6 |
| tutte le esche / attaccante | Internet (IP e DNS) | No | RS1 | `check.sh` (sul Mac) |
| tutte le esche / attaccante | host (`host.docker.internal`, gateway, porte 22/2375/2376) | No | RS7 | `check.sh` (sul Mac) |
| attaccante via proxy | port forwarding TCP (locale e remoto), sftp | No | il proxy sta su più reti | `ProxyServerTest` |
| attaccante via proxy | agent forwarding, X11 | No | rifiutati per configurazione (`setAgentFactory(null)`, `RejectAllForwardingFilter`) | prova manuale con client OpenSSH durante la revisione |

## Limiti residui da dichiarare

- Il pannello web e il database esca sono sulla stessa rete: il pannello raggiunge il database
  (serve per funzionare) e quindi chi sfruttasse il pannello potrebbe arrivare al database. È voluto:
  è la catena dello scenario, e il ruolo `panel_app` ha solo SELECT.

- Un attaccante che diventa root nell'esca può aprire un proprio servizio in ascolto su `decoy-net`:
  da lì in poi il traffico verso quel servizio non passa dal proxy.
- Dentro l'esca, `SSH_CONNECTION` e "Last login from" mostrano l'IP del proxy, non quello dell'attaccante.

## Come si esegue

```bash
docker compose up -d
bash tests/isolation/check.sh       # scrive tests/isolation/report.md
```

`internal: true` da solo non dimostra l'isolamento dall'host: lo script apre una porta sull'host,
verifica che risponda e che un container su una rete normale la raggiunga (controllo positivo),
poi verifica che dall'esca e dall'attaccante non sia raggiungibile. Il report generato va salvato
nel repository come prova, qualunque sia l'esito.

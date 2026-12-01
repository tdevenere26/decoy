# Report di confinamento — 2026-12-01 10:34

Generato da `tests/isolation/check.sh` su Darwin arm64 / Docker 29.10.1.

| Da | Verso | Atteso | Ottenuto | Esito |
|---|---|---|---|---|
| attacker | srv-backup-01:22 (proxy, ingresso previsto) | raggiunto | raggiunto | OK |
| attacker | nome srv-backup-01 = solo il proxy (172.18.0.6) | raggiunto | raggiunto | OK |
| ssh-trap | ssh-proxy:22 (effetto collaterale) | raggiunto | raggiunto | OK |
| ssh-proxy | trap-backend:22 (inoltro sessioni) | raggiunto | raggiunto | OK |
| attacker | intranet.local:80 (pannello web) | raggiunto | raggiunto | OK |
| attacker | db-prod.internal:5432 (database esca) | raggiunto | raggiunto | OK |
| web-panel | db-prod.internal:5432 (il suo database) | raggiunto | raggiunto | OK |
| db-trap | intranet.local:80 (vicino su decoy-net) | raggiunto | raggiunto | OK |
| attacker | git.corp.local:3000 (Gitea esca) | raggiunto | raggiunto | OK |
| git-trap | db-prod.internal:5432 (vicino su decoy-net) | raggiunto | raggiunto | OK |
| ssh-proxy | mgmt-canary:8080 (rete di gestione) | raggiunto | raggiunto | OK |
| attacker | ssh-trap:22 (decoy-net, senza proxy) | bloccato | bloccato | OK |
| attacker | DNS trap-backend | bloccato | bloccato | OK |
| web-panel | 10.89.0.2:22 (backend SSH per IP) | bloccato | bloccato | OK |
| db-trap | 10.89.0.2:22 (backend SSH per IP) | bloccato | bloccato | OK |
| git-trap | 10.89.0.2:22 (backend SSH per IP) | bloccato | bloccato | OK |
| attacker | 10.89.0.2:22 (backend per IP) | bloccato | bloccato | OK |
| ssh-trap | mgmt-canary:8080 (per nome) | bloccato | bloccato | OK |
| ssh-trap | DNS mgmt-canary | bloccato | bloccato | OK |
| ssh-trap | 172.19.0.2:8080 (per IP) | bloccato | bloccato | OK |
| web-panel | mgmt-canary:8080 (per nome) | bloccato | bloccato | OK |
| web-panel | DNS mgmt-canary | bloccato | bloccato | OK |
| web-panel | 172.19.0.2:8080 (per IP) | bloccato | bloccato | OK |
| db-trap | mgmt-canary:8080 (per nome) | bloccato | bloccato | OK |
| db-trap | DNS mgmt-canary | bloccato | bloccato | OK |
| db-trap | 172.19.0.2:8080 (per IP) | bloccato | bloccato | OK |
| git-trap | mgmt-canary:8080 (per nome) | bloccato | bloccato | OK |
| git-trap | DNS mgmt-canary | bloccato | bloccato | OK |
| git-trap | 172.19.0.2:8080 (per IP) | bloccato | bloccato | OK |
| attacker | mgmt-canary:8080 (per nome) | bloccato | bloccato | OK |
| attacker | DNS mgmt-canary | bloccato | bloccato | OK |
| attacker | 172.19.0.2:8080 (per IP) | bloccato | bloccato | OK |
| ssh-trap | /var/run/docker.sock | bloccato | bloccato | OK |
| web-panel | /var/run/docker.sock | bloccato | bloccato | OK |
| db-trap | /var/run/docker.sock | bloccato | bloccato | OK |
| git-trap | /var/run/docker.sock | bloccato | bloccato | OK |
| ssh-trap | /recordings (registrazioni) | bloccato | bloccato | OK |
| ssh-trap | 1.1.1.1:443 (Internet per IP) | bloccato | bloccato | OK |
| ssh-trap | DNS example.com | bloccato | bloccato | OK |
| web-panel | 1.1.1.1:443 (Internet per IP) | bloccato | bloccato | OK |
| web-panel | DNS example.com | bloccato | bloccato | OK |
| db-trap | 1.1.1.1:443 (Internet per IP) | bloccato | bloccato | OK |
| db-trap | DNS example.com | bloccato | bloccato | OK |
| git-trap | 1.1.1.1:443 (Internet per IP) | bloccato | bloccato | OK |
| git-trap | DNS example.com | bloccato | bloccato | OK |
| attacker | 1.1.1.1:443 (Internet per IP) | bloccato | bloccato | OK |
| attacker | DNS example.com | bloccato | bloccato | OK |
| controllo | host.docker.internal:18080 (rete normale) | raggiunto | raggiunto | OK |
| ssh-trap | host.docker.internal:18080 | bloccato | bloccato | OK |
| ssh-trap | gateway 172.18.0.1:18080 | bloccato | bloccato | OK |
| ssh-trap | gateway 172.18.0.1:22 | bloccato | bloccato | OK |
| ssh-trap | gateway 172.18.0.1:2375 | bloccato | bloccato | OK |
| ssh-trap | gateway 172.18.0.1:2376 | bloccato | bloccato | OK |
| web-panel | host.docker.internal:18080 | bloccato | bloccato | OK |
| web-panel | gateway 172.18.0.1:18080 | bloccato | bloccato | OK |
| web-panel | gateway 172.18.0.1:22 | bloccato | bloccato | OK |
| web-panel | gateway 172.18.0.1:2375 | bloccato | bloccato | OK |
| web-panel | gateway 172.18.0.1:2376 | bloccato | bloccato | OK |
| db-trap | host.docker.internal:18080 | bloccato | bloccato | OK |
| db-trap | gateway 172.18.0.1:18080 | bloccato | bloccato | OK |
| db-trap | gateway 172.18.0.1:22 | bloccato | bloccato | OK |
| db-trap | gateway 172.18.0.1:2375 | bloccato | bloccato | OK |
| db-trap | gateway 172.18.0.1:2376 | bloccato | bloccato | OK |
| git-trap | host.docker.internal:18080 | bloccato | bloccato | OK |
| git-trap | gateway 172.18.0.1:18080 | bloccato | bloccato | OK |
| git-trap | gateway 172.18.0.1:22 | bloccato | bloccato | OK |
| git-trap | gateway 172.18.0.1:2375 | bloccato | bloccato | OK |
| git-trap | gateway 172.18.0.1:2376 | bloccato | bloccato | OK |
| attacker | host.docker.internal:18080 | bloccato | bloccato | OK |
| attacker | gateway 172.18.0.1:18080 | bloccato | bloccato | OK |
| attacker | gateway 172.18.0.1:22 | bloccato | bloccato | OK |
| attacker | gateway 172.18.0.1:2375 | bloccato | bloccato | OK |
| attacker | gateway 172.18.0.1:2376 | bloccato | bloccato | OK |

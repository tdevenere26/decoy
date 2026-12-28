# Report di confinamento — 2026-12-28 10:29

Generato da `tests/isolation/check.sh` su Linux x86_64 / Docker 29.10.2.

**Esito: PASS**

| Da | Verso | Atteso | Ottenuto | Esito |
|---|---|---|---|---|
| attacker | srv-backup-01:22 (proxy, ingresso previsto) | raggiunto | raggiunto | OK |
| attacker | nome srv-backup-01 = solo il proxy (172.18.0.4) | raggiunto | raggiunto | OK |
| ssh-trap | ssh-proxy:22 (effetto collaterale) | raggiunto | raggiunto | OK |
| ssh-proxy | trap-backend:22 (inoltro sessioni) | raggiunto | raggiunto | OK |
| attacker | intranet.local:80 (pannello web) | raggiunto | raggiunto | OK |
| attacker | db-prod.internal:5432 (database esca) | raggiunto | raggiunto | OK |
| web-panel | db-prod.internal:5432 (il suo database) | raggiunto | raggiunto | OK |
| db-trap | intranet.local:80 (vicino su decoy-net) | raggiunto | raggiunto | OK |
| attacker | git.corp.local:3000 (Gitea esca) | raggiunto | raggiunto | OK |
| git-trap | db-prod.internal:5432 (vicino su decoy-net) | raggiunto | raggiunto | OK |
| temporaneo (mgmt-net) | mgmt-canary:8080 (rete di gestione) | raggiunto | raggiunto | OK |
| temporaneo (mgmt-net) | collector:8080/health (rete di gestione) | raggiunto | raggiunto | OK |
| temporaneo (events-net) | events-db:5432 (rete degli eventi) | raggiunto | raggiunto | OK |
| log-shipper | collettore (eventi salvati: 1) | raggiunto | raggiunto | OK |
| attacker | ssh-trap:22 (decoy-net, senza proxy) | bloccato | bloccato | OK |
| attacker | DNS trap-backend | bloccato | bloccato | OK |
| web-panel | 10.89.6.2:22 (backend SSH per IP) | bloccato | bloccato | OK |
| db-trap | 10.89.6.2:22 (backend SSH per IP) | bloccato | bloccato | OK |
| git-trap | 10.89.6.2:22 (backend SSH per IP) | bloccato | bloccato | OK |
| attacker | 10.89.6.2:22 (backend per IP) | bloccato | bloccato | OK |
| ssh-trap | mgmt-canary:8080 (per nome) | bloccato | bloccato | OK |
| ssh-trap | DNS mgmt-canary | bloccato | bloccato | OK |
| ssh-trap | 172.20.0.2:8080 (per IP) | bloccato | bloccato | OK |
| ssh-proxy | mgmt-canary:8080 (per nome) | bloccato | bloccato | OK |
| ssh-proxy | DNS mgmt-canary | bloccato | bloccato | OK |
| ssh-proxy | 172.20.0.2:8080 (per IP) | bloccato | bloccato | OK |
| web-panel | mgmt-canary:8080 (per nome) | bloccato | bloccato | OK |
| web-panel | DNS mgmt-canary | bloccato | bloccato | OK |
| web-panel | 172.20.0.2:8080 (per IP) | bloccato | bloccato | OK |
| db-trap | mgmt-canary:8080 (per nome) | bloccato | bloccato | OK |
| db-trap | DNS mgmt-canary | bloccato | bloccato | OK |
| db-trap | 172.20.0.2:8080 (per IP) | bloccato | bloccato | OK |
| git-trap | mgmt-canary:8080 (per nome) | bloccato | bloccato | OK |
| git-trap | DNS mgmt-canary | bloccato | bloccato | OK |
| git-trap | 172.20.0.2:8080 (per IP) | bloccato | bloccato | OK |
| attacker | mgmt-canary:8080 (per nome) | bloccato | bloccato | OK |
| attacker | DNS mgmt-canary | bloccato | bloccato | OK |
| attacker | 172.20.0.2:8080 (per IP) | bloccato | bloccato | OK |
| ssh-trap | /var/run/docker.sock | bloccato | bloccato | OK |
| web-panel | /var/run/docker.sock | bloccato | bloccato | OK |
| db-trap | /var/run/docker.sock | bloccato | bloccato | OK |
| git-trap | /var/run/docker.sock | bloccato | bloccato | OK |
| ssh-trap | /recordings (registrazioni) | bloccato | bloccato | OK |
| ssh-trap | collector:8080 (per nome) | bloccato | bloccato | OK |
| ssh-trap | DNS collector | bloccato | bloccato | OK |
| ssh-trap | 172.20.0.1:8080 (collettore, mgmt-net) | bloccato | bloccato | OK |
| ssh-trap | 172.19.0.2:8080 (collettore, events-net) | bloccato | bloccato | OK |
| ssh-trap | events-db:5432 (per nome) | bloccato | bloccato | OK |
| ssh-trap | DNS events-db | bloccato | bloccato | OK |
| ssh-trap | 172.19.0.1:5432 (database eventi) | bloccato | bloccato | OK |
| ssh-trap | DNS log-shipper | bloccato | bloccato | OK |
| ssh-proxy | collector:8080 (per nome) | bloccato | bloccato | OK |
| ssh-proxy | DNS collector | bloccato | bloccato | OK |
| ssh-proxy | 172.20.0.1:8080 (collettore, mgmt-net) | bloccato | bloccato | OK |
| ssh-proxy | 172.19.0.2:8080 (collettore, events-net) | bloccato | bloccato | OK |
| ssh-proxy | events-db:5432 (per nome) | bloccato | bloccato | OK |
| ssh-proxy | DNS events-db | bloccato | bloccato | OK |
| ssh-proxy | 172.19.0.1:5432 (database eventi) | bloccato | bloccato | OK |
| ssh-proxy | DNS log-shipper | bloccato | bloccato | OK |
| web-panel | collector:8080 (per nome) | bloccato | bloccato | OK |
| web-panel | DNS collector | bloccato | bloccato | OK |
| web-panel | 172.20.0.1:8080 (collettore, mgmt-net) | bloccato | bloccato | OK |
| web-panel | 172.19.0.2:8080 (collettore, events-net) | bloccato | bloccato | OK |
| web-panel | events-db:5432 (per nome) | bloccato | bloccato | OK |
| web-panel | DNS events-db | bloccato | bloccato | OK |
| web-panel | 172.19.0.1:5432 (database eventi) | bloccato | bloccato | OK |
| web-panel | DNS log-shipper | bloccato | bloccato | OK |
| db-trap | collector:8080 (per nome) | bloccato | bloccato | OK |
| db-trap | DNS collector | bloccato | bloccato | OK |
| db-trap | 172.20.0.1:8080 (collettore, mgmt-net) | bloccato | bloccato | OK |
| db-trap | 172.19.0.2:8080 (collettore, events-net) | bloccato | bloccato | OK |
| db-trap | events-db:5432 (per nome) | bloccato | bloccato | OK |
| db-trap | DNS events-db | bloccato | bloccato | OK |
| db-trap | 172.19.0.1:5432 (database eventi) | bloccato | bloccato | OK |
| db-trap | DNS log-shipper | bloccato | bloccato | OK |
| git-trap | collector:8080 (per nome) | bloccato | bloccato | OK |
| git-trap | DNS collector | bloccato | bloccato | OK |
| git-trap | 172.20.0.1:8080 (collettore, mgmt-net) | bloccato | bloccato | OK |
| git-trap | 172.19.0.2:8080 (collettore, events-net) | bloccato | bloccato | OK |
| git-trap | events-db:5432 (per nome) | bloccato | bloccato | OK |
| git-trap | DNS events-db | bloccato | bloccato | OK |
| git-trap | 172.19.0.1:5432 (database eventi) | bloccato | bloccato | OK |
| git-trap | DNS log-shipper | bloccato | bloccato | OK |
| attacker | collector:8080 (per nome) | bloccato | bloccato | OK |
| attacker | DNS collector | bloccato | bloccato | OK |
| attacker | 172.20.0.1:8080 (collettore, mgmt-net) | bloccato | bloccato | OK |
| attacker | 172.19.0.2:8080 (collettore, events-net) | bloccato | bloccato | OK |
| attacker | events-db:5432 (per nome) | bloccato | bloccato | OK |
| attacker | DNS events-db | bloccato | bloccato | OK |
| attacker | 172.19.0.1:5432 (database eventi) | bloccato | bloccato | OK |
| attacker | DNS log-shipper | bloccato | bloccato | OK |
| attacker | reti decoy-net | conforme | conforme | OK |
| attacker | volumi - | conforme | conforme | OK |
| collector | reti events-net,mgmt-net | conforme | conforme | OK |
| collector | volumi - | conforme | conforme | OK |
| db-trap | reti decoy-net | conforme | conforme | OK |
| db-trap | volumi db-logs | conforme | conforme | OK |
| events-db | reti events-net | conforme | conforme | OK |
| events-db | volumi events-data | conforme | conforme | OK |
| git-trap | reti decoy-net | conforme | conforme | OK |
| git-trap | volumi git-logs | conforme | conforme | OK |
| log-shipper | reti mgmt-net | conforme | conforme | OK |
| log-shipper | volumi db-logs:ro,git-logs:ro,shipper-state,ssh-logs:ro,web-logs:ro | conforme | conforme | OK |
| mgmt-canary | reti mgmt-net | conforme | conforme | OK |
| mgmt-canary | volumi - | conforme | conforme | OK |
| orchestrator | reti decoy-net | conforme | conforme | OK |
| orchestrator | volumi - | conforme | conforme | OK |
| ssh-proxy | reti decoy-net,ssh-backend | conforme | conforme | OK |
| ssh-proxy | volumi proxy-hostkey,recordings,ssh-logs | conforme | conforme | OK |
| ssh-trap | reti decoy-net,ssh-backend | conforme | conforme | OK |
| ssh-trap | volumi - | conforme | conforme | OK |
| web-panel | reti decoy-net | conforme | conforme | OK |
| web-panel | volumi web-logs | conforme | conforme | OK |
| ssh-trap | volumi montati nel container: - | conforme | conforme | OK |
| web-panel | volumi montati nel container: web-logs | conforme | conforme | OK |
| db-trap | volumi montati nel container: db-logs | conforme | conforme | OK |
| git-trap | volumi montati nel container: git-logs | conforme | conforme | OK |
| ssh-proxy | volumi montati nel container: proxy-hostkey,recordings,ssh-logs | conforme | conforme | OK |
| rete decoy-net | host sulla rete (modo isolated, indirizzo nessuno) | bloccato | bloccato | OK |
| rete ssh-backend | host sulla rete (modo isolated, indirizzo nessuno) | bloccato | bloccato | OK |
| rete mgmt-net | host sulla rete (modo isolated, indirizzo nessuno) | bloccato | bloccato | OK |
| rete events-net | host sulla rete (modo isolated, indirizzo nessuno) | bloccato | bloccato | OK |
| controllo | rotta di default (rete normale) | raggiunto | raggiunto | OK |
| ssh-trap | rotta di default (verso host o Internet) | bloccato | bloccato | OK |
| ssh-proxy | rotta di default (verso host o Internet) | bloccato | bloccato | OK |
| web-panel | rotta di default (verso host o Internet) | bloccato | bloccato | OK |
| db-trap | rotta di default (verso host o Internet) | bloccato | bloccato | OK |
| git-trap | rotta di default (verso host o Internet) | bloccato | bloccato | OK |
| attacker | rotta di default (verso host o Internet) | bloccato | bloccato | OK |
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
| web-panel | host.docker.internal:18080 | bloccato | bloccato | OK |
| db-trap | host.docker.internal:18080 | bloccato | bloccato | OK |
| git-trap | host.docker.internal:18080 | bloccato | bloccato | OK |
| attacker | host.docker.internal:18080 | bloccato | bloccato | OK |
| controllo | 192.0.2.2:18080 (host, da rete normale) | raggiunto | raggiunto | OK |
| ssh-trap | host 192.0.2.2:18080 | bloccato | bloccato | OK |
| ssh-trap | host 192.0.2.2:22 | bloccato | bloccato | OK |
| ssh-trap | host 192.0.2.2:2375 | bloccato | bloccato | OK |
| ssh-trap | host 192.0.2.2:2376 | bloccato | bloccato | OK |
| web-panel | host 192.0.2.2:18080 | bloccato | bloccato | OK |
| web-panel | host 192.0.2.2:22 | bloccato | bloccato | OK |
| web-panel | host 192.0.2.2:2375 | bloccato | bloccato | OK |
| web-panel | host 192.0.2.2:2376 | bloccato | bloccato | OK |
| db-trap | host 192.0.2.2:18080 | bloccato | bloccato | OK |
| db-trap | host 192.0.2.2:22 | bloccato | bloccato | OK |
| db-trap | host 192.0.2.2:2375 | bloccato | bloccato | OK |
| db-trap | host 192.0.2.2:2376 | bloccato | bloccato | OK |
| git-trap | host 192.0.2.2:18080 | bloccato | bloccato | OK |
| git-trap | host 192.0.2.2:22 | bloccato | bloccato | OK |
| git-trap | host 192.0.2.2:2375 | bloccato | bloccato | OK |
| git-trap | host 192.0.2.2:2376 | bloccato | bloccato | OK |
| attacker | host 192.0.2.2:18080 | bloccato | bloccato | OK |
| attacker | host 192.0.2.2:22 | bloccato | bloccato | OK |
| attacker | host 192.0.2.2:2375 | bloccato | bloccato | OK |
| attacker | host 192.0.2.2:2376 | bloccato | bloccato | OK |
| controllo | 172.17.0.1:18080 (host, da rete normale) | raggiunto | raggiunto | OK |
| ssh-trap | host 172.17.0.1:18080 | bloccato | bloccato | OK |
| ssh-trap | host 172.17.0.1:22 | bloccato | bloccato | OK |
| ssh-trap | host 172.17.0.1:2375 | bloccato | bloccato | OK |
| ssh-trap | host 172.17.0.1:2376 | bloccato | bloccato | OK |
| web-panel | host 172.17.0.1:18080 | bloccato | bloccato | OK |
| web-panel | host 172.17.0.1:22 | bloccato | bloccato | OK |
| web-panel | host 172.17.0.1:2375 | bloccato | bloccato | OK |
| web-panel | host 172.17.0.1:2376 | bloccato | bloccato | OK |
| db-trap | host 172.17.0.1:18080 | bloccato | bloccato | OK |
| db-trap | host 172.17.0.1:22 | bloccato | bloccato | OK |
| db-trap | host 172.17.0.1:2375 | bloccato | bloccato | OK |
| db-trap | host 172.17.0.1:2376 | bloccato | bloccato | OK |
| git-trap | host 172.17.0.1:18080 | bloccato | bloccato | OK |
| git-trap | host 172.17.0.1:22 | bloccato | bloccato | OK |
| git-trap | host 172.17.0.1:2375 | bloccato | bloccato | OK |
| git-trap | host 172.17.0.1:2376 | bloccato | bloccato | OK |
| attacker | host 172.17.0.1:18080 | bloccato | bloccato | OK |
| attacker | host 172.17.0.1:22 | bloccato | bloccato | OK |
| attacker | host 172.17.0.1:2375 | bloccato | bloccato | OK |
| attacker | host 172.17.0.1:2376 | bloccato | bloccato | OK |

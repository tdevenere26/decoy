# Catene di attacco

Una catena è un file YAML: chi attacca, cosa fa, passo per passo, e quali allarmi Decoy deve generare.
Le esegue l'[orchestratore](../orchestrator/README.md). Responsabile: Roberta.

| File | Percorso | Allarmi attesi |
|---|---|---|
| `A-web.yaml` | pannello web: login debole, SQL injection, path traversal | T1078/web, T1190/web, T1083/web |
| `B-ssh.yaml` | esca SSH: ricognizione fino a `backup.conf` (HT-03) | T1078/ssh, T1552.001/ssh |
| `C-pipeline.yaml` | esca SSH → Gitea, vecchio commit (HT-02) → database | T1078/ssh, T1078/git, T1552.001/git, T1078/db |
| `D-pivot.yaml` | esca SSH (HT-03) → database, collegandosi da dentro l'esca | T1078/ssh, T1552.001/ssh, T1078/db |
| `E-esfiltrazione.yaml` | come D, con copia del database fatta uscire dal canale SSH | T1078/ssh, T1552.001/ssh, T1078/db |
| `web-db.yaml` | pannello web: SQL injection, documento con HT-01 → database | T1078/web, T1190/web, T1552.001/web, T1078/db |
| `esempio.yaml` | la catena minima: due step SSH che si passano un valore | T1078/ssh, T1552.001/ssh |
| `benigna.yaml` | un impiegato usa il pannello: login, ricerca, documento, logout | nessuno |

Un attacco deve aprire **un solo** allarme, a nome dell'indirizzo da cui parte la catena. Nelle
catene D ed E il database vede l'indirizzo dell'esca SSH: l'allarme deve restare comunque uno.

Tecniche MITRE ATT&CK: T1078 uso di credenziali valide, T1083 esplorazione di file, T1190 attacco a
un'applicazione esposta, T1552.001 credenziali lette in un file.

## Aggiungere una catena

Basta un file nuovo in questa cartella (RNF7). Il formato è in
[`schemas/chain.schema.json`](../schemas/chain.schema.json); l'esempio più semplice è `esempio.yaml`.

1. `allowed_targets`: tutti i bersagli, `host:porta`. Uno step verso un altro bersaglio non è valido.
2. `vars`: le credenziali di partenza, uguali a quelle di `.env.example`. Una password trovata
   durante l'attacco va **estratta** (`extract`), non scritta qui.
3. `steps`: di tipo `ssh`, `http` o `db`. In `extract` ogni espressione ha un solo gruppo tra
   parentesi; il valore trovato si usa dopo come `${nome}` (solo minuscole, cifre e `_`).
4. `expected.alerts`: le coppie tecnica/esca, tutte e solo quelle. Lista vuota per una catena benigna.

```bash
./mvnw -B -pl orchestrator -am verify      # ogni file di questa cartella deve essere valido
bash tests/e2e/chains.sh nome-senza-yaml   # la prova vera, con il confronto
```

Le credenziali in questi file sono dati delle esche, inventati: non aprono nulla fuori dal laboratorio.

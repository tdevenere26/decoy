## Eventi delle sessioni SSH dal proxy (passo 8)

Il proxy SSH, oltre alle registrazioni `.cast`, scrive ora gli eventi delle sessioni in
`/var/log/decoy/ssh/events.jsonl` (volume `ssh-logs`, montato solo nel proxy: fuori dall'esca,
un attaccante root nell'esca non lo raggiunge). Il collettore li traduce con un adattatore nuovo.

### Eventi
- `ssh.auth.failed` / `ssh.auth.success`: username, motivo del rifiuto, banner del client.
  **La password non viene mai scritta.**
- `ssh.session.open` / `ssh.session.close`: comando (o shell), terminale, nome della registrazione
  `.cast`, codice d'uscita. Anche quando la sessione finisce per un errore.
- Tutti gli eventi di una connessione hanno lo stesso `conn`, che diventa il `session_id`.
- Nel collettore: `login_attempt`, `login_success`, `ssh_session_state` (aperta/chiusa). I comandi
  non vengono estratti: si registra il flusso del terminale (decisione #1).

### Prove
- `ProxyServerTest`: login sbagliato senza password nel file, comando con login/apertura/chiusura
  sulla stessa connessione e con il nome del `.cast` giusto, username con "a capo" che NON crea
  righe finte. Proxy: 33 test.
- `SshAdapterTest` e test d'integrazione del collettore con 7 righe **vere** del proxy (login
  sbagliato, comando con exit 7, shell interattiva): collettore 42 test.
- `tests/collector/compose.sh`: 14 OK, le quattro esche con l'origine giusta.
- `tests/e2e/ssh-recording.sh` e `tests/hardening/check.sh`: PASS con il proxy nuovo.

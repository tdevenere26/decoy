# Requisiti rimasti in parte: che cosa si chiude

| Requisito | Prima | Adesso |
|---|---|---|
| RF12 | una trappola spenta restava "Attiva" | ogni esca lascia un segno di vita ogni 30 s nel proprio log; dopo 90 s di silenzio la dashboard dice "Nessun segnale" |
| RF24 | mancavano connessione e timeout; stato e fine della sessione mai aggiornati | eventi `ssh.connection.open` e `ssh.connection.close` (chiusura o timeout); `sessions.state_` e `ended_at` seguono gli eventi |
| RF30 | in push solo gli eventi | anche gli allarmi viaggiano sul canale SSE; la rilettura ogni 2,5 s resta come ripiego |
| RF10 | un comando SSH senza honeytoken non aveva tecnica | T1059.004 (Unix Shell); ogni step delle catene ha la sua tecnica |
| RS8 | HT-01..04 scritti a mano nel `.env` | `scripts/genera-env.sh` li genera casuali |
| RS12 | su Linux dipendeva da chi installa | `scripts/avvia.sh` non avvia le esche se il root del container è root sul computer |
| RS17 | una password dentro un comando restava leggibile | il collettore la sostituisce con `[nascosto]`, tranne quando è un honeytoken (riconosciuto dall'impronta) |

Corretto anche un difetto: con HT-04 revocato il login di `svc-backup` veniva scartato; ora resta come accesso, con
`honeytoken_revoked`.

Trovato dalla catena C mentre provavamo queste modifiche: Java ricorda per 10 secondi i nomi non trovati, quindi chi
cercava l'esca SSH durante il ripristino la rendeva irraggiungibile anche dopo. Il proxy ora non li ricorda.

## Che cosa resta fuori
- RS17: la registrazione della sessione resta una copia fedele (RF31) e contiene ciò che si digita.
- RF12: la prova di accettazione con un operatore va fatta con una persona.
- RF2 e RF27 non cambiano.
- `docker compose up` lanciato a mano non passa dai controlli di `scripts/avvia.sh`.

## Prove nuove
`CredentialMaskTest`, stati della sessione e trappole silenziose in `CollectorIntegrationTest`, connessione, timeout e
segnale di vita in `ProxyServerTest`, allarme in push in `ApiIntegrationTest`, `tests/scripts/avvio.sh`, punto 5c di
`tests/e2e/raccolta-eventi.sh` (le quattro esche spente e riaccese).

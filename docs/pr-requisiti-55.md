# RF2, RF27 e RS17 completi

| Requisito | Prima | Adesso |
|---|---|---|
| RF2 | per una trappola nuova bisognava modificare `traps.yaml`, `application.properties`, Compose e Fluent Bit | si aggiungono solo file: la cartella `traps/<tipo>/` e il suo adattatore. Script, collettore e Fluent Bit li trovano da soli (`traps/README.md`) |
| RF27 | due vulnerabilità vere, tutte e due nel pannello web | anche l'esca SSH ne ha una: path traversal nel sito interno di stato (nginx, `alias` senza barra finale). La catena B la sfrutta a ogni build |
| RS17 | nella registrazione SSH restavano le password digitate | il proxy le nasconde prima di scrivere, in eventi e registrazioni. Gli honeytoken restano leggibili |

## Come funziona RS17
Digitando, la password arriva un tasto alla volta. Il proxy tiene in memoria la riga finché non è finita, cerca le
credenziali sul testo come si legge a schermo (Backspace, Ctrl-U, colori, a capo automatico) e poi scrive. Ordine e
istanti degli eventi non cambiano. Se il proxy viene ucciso si perde al massimo la riga in corso. La ricerca è in
`common` (`CredentialText`), la stessa per proxy e collettore.

Limite: si riconoscono le forme in cui una credenziale compare di solito, non una parola qualsiasi.

## Confinamento della vulnerabilità nuova
nginx risponde solo su 127.0.0.1 dentro l'esca: da fuori non si raggiunge (provato). Legge file finti di `www-data`.

## Prove nuove
`CredentialTextTest`, cinque casi in `AsciicastWriterTest`, tre in `LiveTranscriptTest`, `ssh-recording.sh` punto 8,
`ssh-honeytoken.sh` punto RF27, `avvio.sh` con un plugin, `tests/e2e/nuova-trappola.sh`: aggiunge un server FTP a una
copia pulita del repository, controlla con Git che nessun file esistente cambi, lo attacca e aspetta l'allarme.

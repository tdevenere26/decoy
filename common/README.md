# common
Schema evento comune in Java: `EventSchema` controlla un evento contro `schemas/event.schema.json`
(lo schema viene copiato nel jar dalla cartella `schemas/`, che resta il contratto del gruppo).
Lo usa il collettore su ogni evento prima di salvarlo.

Test: `./mvnw -pl common verify` (gli esempi di `schemas/examples` devono essere validi, gli eventi
sbagliati respinti). Responsabile: Libera.

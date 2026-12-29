# Raccolta dei log delle esche (passo 8, RF9 RS3): Fluent Bit legge i file di log dai volumi
# delle esche, in sola lettura, e li invia al collettore con il token di ciascuna sorgente.
# Nessun token nell'immagine: arrivano all'avvio dal .env. Gira come root SENZA capability
# (cap_drop: ALL in docker-compose.yml): legge solo i file con permessi 644 e scrive solo nel
# suo volume di stato.
FROM fluent/fluent-bit:5.2.2
COPY fluent-bit.conf /fluent-bit/etc/fluent-bit.conf
# cartella dei plugin (RF2): Fluent Bit non parte se la ricerca non trova nessun file
COPY plugins/ /fluent-bit/etc/plugins/

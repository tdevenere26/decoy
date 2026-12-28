# Database degli eventi (passo 2 di Libera): PostgreSQL 17, separato dal database esca.
# Lo schema entra nell'immagine e si crea da solo al primo avvio (volume vuoto).
# Nessuna password nell'immagine: arriva all'avvio (EVENTS_DB_PASSWORD).
FROM postgres:17
COPY 01_schema.sql /docker-entrypoint-initdb.d/
# ruolo di sola lettura per l'API della dashboard: lo esegue il servizio api-db-role di
# compose.dashboard.yml, non il primo avvio (deve funzionare anche su un volume già pieno)
COPY --chmod=0755 ruoli/api-ro.sh /usr/local/bin/api-ro.sh

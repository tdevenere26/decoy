# Database degli eventi (passo 2 di Libera): PostgreSQL 17, separato dal database esca.
# Lo schema entra nell'immagine e si crea da solo al primo avvio (volume vuoto).
# Nessuna password nell'immagine: arriva all'avvio (EVENTS_DB_PASSWORD).
FROM postgres:17
COPY 01_schema.sql /docker-entrypoint-initdb.d/
# ruolo di sola lettura per l'API della dashboard (solo se arriva API_DB_PASSWORD)
COPY --chmod=0755 02_api_ro.sh /docker-entrypoint-initdb.d/

# Database esca: PostgreSQL 17 vero, con soli dati finti.
# Ogni tentativo di connessione (riuscito o fallito) finisce nel log JSON su /var/log/decoy/db,
# un volume che leggerà Fluent Bit (passo 8). Nessuna password nell'immagine: arrivano all'avvio.
FROM postgres:17

RUN mkdir -p /var/log/decoy/db && chown postgres:postgres /var/log/decoy/db
COPY initdb/ /docker-entrypoint-initdb.d/

CMD ["postgres", \
     "-c", "listen_addresses=*", \
     "-c", "temp_file_limit=100MB", \
     "-c", "log_connections=on", \
     "-c", "log_disconnections=on", \
     "-c", "logging_collector=on", \
     "-c", "log_destination=jsonlog", \
     "-c", "log_directory=/var/log/decoy/db", \
     "-c", "log_filename=postgresql.log", \
     "-c", "log_file_mode=0644", \
     "-c", "log_rotation_age=0", \
     "-c", "log_rotation_size=50MB"]

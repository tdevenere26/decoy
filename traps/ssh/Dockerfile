# Esca SSH: un vero server OpenSSH su Debian, con utenti e file inventati.
# Non contiene password: gli utenti vengono creati all'avvio da entrypoint.sh (variabile DECOY_USERS).
FROM debian:bookworm-slim

# Pacchetti di un piccolo server reale. git serve all'utente deploy per il Gitea esca.
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
      openssh-server bash procps iproute2 curl ca-certificates less nano cron git nginx-light \
 && rm -rf /var/lib/apt/lists/* \
 && mkdir -p /run/sshd \
 && rm -f /etc/ssh/ssh_host_*

# pg_dump (usato da backup.sh) deve essere della stessa versione del database esca (PostgreSQL
# 17): quello di Debian 12 è il 15 e si rifiuta di funzionare ("server version mismatch"), mentre
# backup.log racconta backup riusciti. Il client 17 viene dal repository ufficiale di PostgreSQL.
RUN install -d /usr/share/postgresql-common/pgdg \
 && curl -fsSL -o /usr/share/postgresql-common/pgdg/apt.postgresql.org.asc \
      https://www.postgresql.org/media/keys/ACCC4CF8.asc \
 && echo "deb [signed-by=/usr/share/postgresql-common/pgdg/apt.postgresql.org.asc] https://apt.postgresql.org/pub/repos/apt bookworm-pgdg main" \
      > /etc/apt/sources.list.d/pgdg.list \
 && apt-get update \
 && apt-get install -y --no-install-recommends postgresql-client-17 \
 && rm -rf /var/lib/apt/lists/*

COPY sshd_config /etc/ssh/sshd_config
COPY rootfs/ /
COPY entrypoint.sh /usr/local/sbin/entrypoint.sh
# RF26: job pianificati e un servizio web veri. nginx ascolta SOLO su 127.0.0.1 (conf.d/stato.conf): su
# decoy-net sarebbe una porta dell'esca raggiungibile senza passare dal proxy che registra. cron ignora i
# file che altri possono scrivere. La cartella dei crontab si può attraversare: con no-new-privileges il
# programma "crontab" non ha il suo gruppo, e senza questo "crontab -l" darebbe un errore.
#
# RF27, VULNERABILITÀ VOLUTA: in stato.conf manca la barra finale di "location /report", quindi
# /report../altro esce dalla cartella dei report (path traversal, CWE-22). Chi è nell'esca legge così i file
# di www-data in /srv/stato/riservato, che i permessi gli negano. Tutto resta dentro il container. Il
# commento sta qui e non in stato.conf perché l'attaccante può leggere quel file.
RUN chmod 0755 /usr/local/sbin/entrypoint.sh \
 && rm -f /etc/nginx/sites-enabled/default \
 && chmod 0644 /etc/cron.d/* \
 && chown -R root:www-data /srv/stato/riservato && chmod 0750 /srv/stato/riservato && chmod 0640 /srv/stato/riservato/* \
 && chmod 1731 /var/spool/cron/crontabs

EXPOSE 22
ENTRYPOINT ["/usr/local/sbin/entrypoint.sh"]
# -D: resta in primo piano (il container vive finché vive sshd); -e: log su stderr (docker logs)
CMD ["/usr/sbin/sshd", "-D", "-e"]

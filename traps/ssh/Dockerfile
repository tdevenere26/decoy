# Esca SSH: un vero server OpenSSH su Debian, con utenti e file inventati.
# Non contiene password: gli utenti vengono creati all'avvio da entrypoint.sh (variabile DECOY_USERS).
FROM debian:bookworm-slim

# Pacchetti di un piccolo server reale. git serve all'utente deploy per il Gitea esca.
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
      openssh-server bash procps iproute2 curl ca-certificates less nano cron git \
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
RUN chmod 0755 /usr/local/sbin/entrypoint.sh

EXPOSE 22
ENTRYPOINT ["/usr/local/sbin/entrypoint.sh"]
# -D: resta in primo piano (il container vive finché vive sshd); -e: log su stderr (docker logs)
CMD ["/usr/sbin/sshd", "-D", "-e"]

# Esca SSH: un vero server OpenSSH su Debian, con utenti e file inventati.
# Non contiene password: gli utenti vengono creati all'avvio da entrypoint.sh (variabile DECOY_USERS).
FROM debian:bookworm-slim

# Pacchetti di un piccolo server reale. postgresql-client fornisce pg_dump, usato da backup.sh;
# git serve all'utente deploy per il Gitea esca.
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
      openssh-server bash procps iproute2 curl ca-certificates less nano cron git \
      postgresql-client \
 && rm -rf /var/lib/apt/lists/* \
 && mkdir -p /run/sshd \
 && rm -f /etc/ssh/ssh_host_*

COPY sshd_config /etc/ssh/sshd_config
COPY rootfs/ /
COPY entrypoint.sh /usr/local/sbin/entrypoint.sh
RUN chmod 0755 /usr/local/sbin/entrypoint.sh

EXPOSE 22
ENTRYPOINT ["/usr/local/sbin/entrypoint.sh"]
# -D: resta in primo piano (il container vive finché vive sshd); -e: log su stderr (docker logs)
CMD ["/usr/sbin/sshd", "-D", "-e"]

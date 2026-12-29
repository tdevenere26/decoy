# Container "attaccante" usato solo per le prove manuali e per i test.
# Sta solo su decoy-net: vede il proxy, non la rete di gestione.
FROM debian:bookworm-slim
RUN apt-get update \
 && apt-get install -y --no-install-recommends openssh-client sshpass curl ca-certificates postgresql-client git \
      nmap netcat-openbsd python3 \
 && rm -rf /var/lib/apt/lists/*
# Il container non ha la capability NET_RAW: nmap usa connessioni TCP normali, senza pacchetti grezzi.
ENV NMAP_UNPRIVILEGED=1
CMD ["bash"]

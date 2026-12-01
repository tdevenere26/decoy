# Container "attaccante" usato solo per le prove manuali e per i test.
# Sta solo su decoy-net: vede il proxy, non la rete di gestione.
FROM debian:bookworm-slim
RUN apt-get update \
 && apt-get install -y --no-install-recommends openssh-client sshpass curl ca-certificates postgresql-client git \
 && rm -rf /var/lib/apt/lists/*
CMD ["bash"]

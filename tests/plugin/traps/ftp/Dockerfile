# Esca FTP: un server FTP vero (pyftpdlib), con un file finto e nessun utente che possa entrare.
FROM debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends python3-pyftpdlib && rm -rf /var/lib/apt/lists/* \
 && useradd --system --uid 10020 --shell /usr/sbin/nologin ftp \
 && mkdir -p /srv/ftp /var/log/decoy/ftp && chown ftp /var/log/decoy/ftp
COPY server.py /usr/local/bin/server.py
USER ftp
CMD ["python3", "/usr/local/bin/server.py"]

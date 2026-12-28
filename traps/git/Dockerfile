# Server Git esca (passo 7, RF19): Gitea vero, con un repository "infra/deploy-pipeline" che
# contiene, nella cronologia, il segreto di una pipeline CI (honeytoken HT-02).
# Immagine "rootless": Gitea gira come utente normale (uid 1000), senza bisogno di capability.
# Nessuna password nell'immagine: utenti e segreto arrivano all'avvio (entrypoint.sh).
FROM gitea/gitea:1.27.3-rootless

USER root
RUN mkdir -p /var/log/decoy/git && chown 1000:1000 /var/log/decoy/git
COPY --chown=1000:1000 seed/ /opt/decoy-seed/
COPY --chmod=0755 entrypoint.sh /usr/local/bin/decoy-entrypoint.sh
USER 1000:1000

# Configurazione di Gitea (non segreta). Ogni variabile GITEA__sezione__CHIAVE diventa una riga
# di app.ini all'avvio. Actions è acceso perché la pipeline ha un segreto (HT-02, RF7), ma nessun runner è
# registrato: nessun workflow viene eseguito. Il resto che non serve all'esca è spento: SSH, iscrizioni,
# migrazioni, pacchetti; i webhook non possono chiamare nessun indirizzo; gli utenti normali non
# possono creare repository né organizzazioni. I log non ruotano: sono evidenze.
ENV GITEA__security__INSTALL_LOCK=true \
    GITEA__database__DB_TYPE=sqlite3 \
    GITEA__server__DOMAIN=git.corp.local \
    GITEA__server__ROOT_URL=http://git.corp.local:3000/ \
    GITEA__server__DISABLE_SSH=true \
    GITEA__server__START_SSH_SERVER=false \
    GITEA__server__OFFLINE_MODE=true \
    GITEA__service__DISABLE_REGISTRATION=true \
    GITEA__service__REQUIRE_SIGNIN_VIEW=true \
    GITEA__actions__ENABLED=true \
    GITEA__repository__DISABLE_MIGRATIONS=true \
    GITEA__security__ALLOWED_HOST_LIST=none \
    GITEA__repository__MAX_CREATION_LIMIT=0 \
    GITEA__service__DEFAULT_ALLOW_CREATE_ORGANIZATION=false \
    GITEA__packages__ENABLED=false \
    GITEA__log__MODE=console,file \
    GITEA__log__ROOT_PATH=/var/log/decoy/git \
    GITEA__log__logger_0X2E_access_0X2E_MODE=accessfile \
    GITEA__log_0X2E_accessfile__MODE=file \
    GITEA__log_0X2E_accessfile__FILE_NAME=access.log \
    GITEA__log_0X2E_accessfile__LOG_ROTATE=false \
    GITEA__log_0X2E_file__LOG_ROTATE=false \
    GITEA__other__SHOW_FOOTER_VERSION=false \
    GITEA__other__SHOW_FOOTER_TEMPLATE_LOAD_TIME=false

EXPOSE 3000
# dumb-init lo avvia l'entrypoint alla fine, con l'ambiente già ripulito dalle password
ENTRYPOINT ["/usr/local/bin/decoy-entrypoint.sh"]

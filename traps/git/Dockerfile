# Server Git esca (passo 7, RF19): Gitea vero, con un repository "infra/deploy-pipeline" che
# contiene, nella cronologia, il segreto di una pipeline CI (honeytoken HT-02).
# Immagine "rootless": Gitea gira come utente normale (uid 1000), senza bisogno di capability.
# Nessuna password nell'immagine: utenti e segreto arrivano all'avvio (entrypoint.sh).
FROM gitea/act_runner:0.6.1@sha256:b5c35d6bdbb9bb25e531230bfc7cc663cb751406cbec90a2a891b85fea54de86 AS runner

FROM gitea/gitea:1.27.3-rootless

USER root
RUN mkdir -p /var/log/decoy/git && chown 1000:1000 /var/log/decoy/git
COPY --chown=1000:1000 seed/ /opt/decoy-seed/
COPY --chmod=0755 entrypoint.sh /usr/local/bin/decoy-entrypoint.sh
COPY --from=runner --chmod=0755 /usr/local/bin/act_runner /usr/local/bin/act_runner
COPY runner.yml /etc/act_runner.yml
USER 1000:1000

# Configurazione di Gitea (non segreta). Ogni variabile GITEA__sezione__CHIAVE diventa una riga
# di app.ini all'avvio. Actions è acceso (RF19): un runner nello stesso container esegue il workflow
# "verifica" a ogni push. Solo l'amministratore può scrivere nel repository, quindi un attaccante non
# decide che cosa viene eseguito. Il resto che non serve all'esca è spento: SSH, iscrizioni,
# migrazioni, pacchetti; i webhook non possono chiamare nessun indirizzo; gli utenti normali non
# possono creare repository né organizzazioni. I log non ruotano: sono evidenze. In access.log l'ora
# ha i millisecondi (ACCESS_LOG_TEMPLATE, per il resto è il formato di Gitea): senza, gli eventi di
# esche diverse nello stesso secondo finiscono nell'ordine sbagliato nel percorso dell'attaccante.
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
    GITEA__log__ACCESS_LOG_TEMPLATE='{{.Ctx.RemoteHost}} - {{.Identity}} {{.Start.Format "[02/Jan/2006:15:04:05.000 -0700]" }} "{{.Ctx.Req.Method}} {{.Ctx.Req.URL.RequestURI}} {{.Ctx.Req.Proto}}" {{.ResponseWriter.Status}} {{.ResponseWriter.Size}} "{{.Ctx.Req.Referer}}" "{{.Ctx.Req.UserAgent}}"' \
    GITEA__log_0X2E_accessfile__MODE=file \
    GITEA__log_0X2E_accessfile__FILE_NAME=access.log \
    GITEA__log_0X2E_accessfile__LOG_ROTATE=false \
    GITEA__log_0X2E_file__LOG_ROTATE=false \
    GITEA__other__SHOW_FOOTER_VERSION=false \
    GITEA__other__SHOW_FOOTER_TEMPLATE_LOAD_TIME=false

EXPOSE 3000
# dumb-init lo avvia l'entrypoint alla fine, con l'ambiente già ripulito dalle password
ENTRYPOINT ["/usr/local/bin/decoy-entrypoint.sh"]

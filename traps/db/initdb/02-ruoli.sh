#!/bin/bash
# Crea i ruoli del database esca. Le password arrivano dalle variabili d'ambiente:
#   PANEL_DB_PASSWORD  - ruolo usato dal pannello web (quello che la SQL injection "eredita")
#   HT01_DB_PASSWORD   - ruolo "backup": la sua password è l'honeytoken HT-01, scritto in un
#                        documento del pannello. Se qualcuno la usa, il log lo mostra.
#   HT02_CI_DB_PASSWORD - ruolo "ci_deploy": la sua password è l'honeytoken HT-02, dimenticata
#                        nella cronologia della pipeline CI sul Gitea esca (traps/git).
#   HT03_SSH_DB_PASSWORD - ruolo "backup_job": la sua password è l'honeytoken HT-03, scritta in
#                        chiaro nell'esca SSH in /opt/backup/backup.conf.
# Un ruolo per ogni honeytoken: dal nome del ruolo nel log si sa quale token è stato usato e,
# quindi, dove l'attaccante l'ha trovato.
set -euo pipefail
: "${PANEL_DB_PASSWORD:?PANEL_DB_PASSWORD mancante}"
: "${HT01_DB_PASSWORD:?HT01_DB_PASSWORD mancante}"
: "${HT02_CI_DB_PASSWORD:?HT02_CI_DB_PASSWORD mancante}"
: "${HT03_SSH_DB_PASSWORD:?HT03_SSH_DB_PASSWORD mancante}"

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
     -v panel_pw="$PANEL_DB_PASSWORD" -v ht01_pw="$HT01_DB_PASSWORD" \
     -v ht02_pw="$HT02_CI_DB_PASSWORD" -v ht03_pw="$HT03_SSH_DB_PASSWORD" <<'SQL'
-- Il pannello: solo lettura, nessun privilegio speciale.
CREATE ROLE panel_app LOGIN PASSWORD :'panel_pw'
    NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT;
GRANT CONNECT ON DATABASE gestionale TO panel_app;
GRANT USAGE ON SCHEMA public TO panel_app;
GRANT SELECT ON clienti, ordini, utenti_pannello TO panel_app;
-- una query lenta iniettata (pg_sleep) viene interrotta dopo 5 secondi
ALTER ROLE panel_app SET statement_timeout = '5s';
-- Le query del pannello NON vanno nel log: il login è vulnerabile (RF27), quindi la password digitata
-- fa parte del testo della query, e le password non si registrano (RS17). Nemmeno gli errori: per una
-- query sbagliata PostgreSQL scrive nel log tutto il testo. La SQL injection resta registrata per
-- intero negli eventi del pannello. Accessi e login falliti del ruolo restano nel log (FATAL e
-- log_connections). Questi due valori li cambia solo il superuser.
ALTER ROLE panel_app SET log_statement = 'none';
ALTER ROLE panel_app SET log_min_messages = 'fatal';
-- al massimo 12 connessioni: il pool del pannello ne usa 10 (più un margine)
ALTER ROLE panel_app CONNECTION LIMIT 12;
-- file temporanei (ordinamenti enormi) al massimo 100 MB per query: lo cambia solo il superuser
ALTER ROLE panel_app SET temp_file_limit = '100MB';

-- Il ruolo dell'honeytoken HT-01: legge clienti e ordini, come un vero utente di backup.
CREATE ROLE backup LOGIN PASSWORD :'ht01_pw'
    NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT;
GRANT CONNECT ON DATABASE gestionale TO backup;
GRANT USAGE ON SCHEMA public TO backup;
GRANT SELECT ON clienti, ordini TO backup;
ALTER ROLE backup SET statement_timeout = '30s';
ALTER ROLE backup SET log_statement = 'all';
-- ATTENZIONE: con psql l'attaccante può azzerare statement_timeout ("SET statement_timeout=0"):
-- è solo un valore predefinito. Il danno lo limitano: queste 3 connessioni al massimo, 100 MB di
-- file temporanei per query (temp_file_limit, che solo il superuser può cambiare) e i limiti di
-- CPU, RAM e processi del container (docker-compose.yml).
ALTER ROLE backup CONNECTION LIMIT 3;
ALTER ROLE backup SET temp_file_limit = '100MB';

-- Il ruolo dell'honeytoken HT-02: l'utente della pipeline di deploy. Legge solo gli ordini (è
-- quello che fa deploy.sh nel repository) e ha gli stessi limiti di backup.
CREATE ROLE ci_deploy LOGIN PASSWORD :'ht02_pw'
    NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT;
GRANT CONNECT ON DATABASE gestionale TO ci_deploy;
GRANT USAGE ON SCHEMA public TO ci_deploy;
GRANT SELECT ON ordini TO ci_deploy;
ALTER ROLE ci_deploy SET statement_timeout = '30s';
ALTER ROLE ci_deploy SET log_statement = 'all';
ALTER ROLE ci_deploy CONNECTION LIMIT 3;
ALTER ROLE ci_deploy SET temp_file_limit = '100MB';

-- Il ruolo dell'honeytoken HT-03: l'utente del backup notturno (backup.sh fa pg_dump di tutto il
-- database, quindi legge tutte le tabelle, ma non scrive). Stessi limiti di backup.
CREATE ROLE backup_job LOGIN PASSWORD :'ht03_pw'
    NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT;
GRANT CONNECT ON DATABASE gestionale TO backup_job;
GRANT USAGE ON SCHEMA public TO backup_job;
GRANT SELECT ON clienti, ordini, utenti_pannello TO backup_job;
-- pg_dump legge anche lo stato dei contatori (le sequenze delle colonne SERIAL)
GRANT SELECT ON ALL SEQUENCES IN SCHEMA public TO backup_job;
ALTER ROLE backup_job SET statement_timeout = '30s';
ALTER ROLE backup_job SET log_statement = 'all';
ALTER ROLE backup_job CONNECTION LIMIT 3;
ALTER ROLE backup_job SET temp_file_limit = '100MB';

-- Nessuno, oltre al proprietario, può creare oggetti nello schema.
REVOKE CREATE ON SCHEMA public FROM PUBLIC;

-- Anche le tabelle temporanee sono scritture su disco: nessuno le può creare in gestionale.
-- E nessuno, oltre al superuser, può entrare negli altri database (dove TEMP è concesso a tutti).
REVOKE TEMPORARY ON DATABASE gestionale FROM PUBLIC;
REVOKE CONNECT ON DATABASE postgres FROM PUBLIC;
REVOKE CONNECT ON DATABASE template1 FROM PUBLIC;

-- I "large object" non dipendono dai permessi sulle tabelle: di default chiunque può crearli.
-- Senza questo blocco, la SQL injection (che ha solo SELECT) potrebbe scrivere sul disco
-- dell'esca fino a riempirlo. Si tolgono le funzioni di scrittura a tutti tranne il superuser.
REVOKE EXECUTE ON FUNCTION
    lo_from_bytea(oid, bytea), lo_create(oid), lo_creat(integer),
    lo_import(text), lo_import(text, oid),
    lowrite(integer, bytea), lo_put(oid, bigint, bytea)
FROM PUBLIC;
SQL

# Accessi da rete: il superuser "postgres" non può entrare dalla rete (solo dall'interno del
# container). Tutti gli altri devono dare la password; i tentativi falliti finiscono nel log.
cat > "$PGDATA/pg_hba.conf" <<'HBA'
# TYPE  DATABASE  USER      ADDRESS  METHOD
local   all       postgres           trust
local   all       all                scram-sha-256
host    all       postgres  all      reject
host    all       all       all      scram-sha-256
HBA

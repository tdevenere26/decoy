#!/bin/bash
# Backup notturno del database verso /srv/backups
source /opt/backup/backup.conf
DEST=/srv/backups/db-$(date +%F).sql.gz
PGPASSWORD="$DB_PASSWORD" pg_dump -h "$DB_HOST" -U "$DB_USER" "$DB_NAME" | gzip > "$DEST"
find /srv/backups -name 'db-*.sql.gz' -mtime +14 -delete

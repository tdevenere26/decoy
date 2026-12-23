-- Inserisce nel database eventi un evento nel formato comune (schemas/event.schema.json),
-- passato come variabile psql "ev". È la corrispondenza campo per campo tra JSON e tabelle che
-- il collettore userà in Java:
--   timestamp -> timestamp_, payload -> details, honeytoken.token_id -> honeytoken_id,
--   mitre_technique e fingerprint -> colonne omonime.
-- Se l'evento porta un session_id, la sessione viene creata la prima volta che compare.
\set ON_ERROR_STOP on
BEGIN;
INSERT INTO sessions(session_id, trap_id, source_ip, ssh_banner, user_agent, state_, started_at)
SELECT e->>'session_id', e->>'trap_id', e->>'source_ip',
       e->'fingerprint'->>'ssh_banner', e->'fingerprint'->>'user_agent',
       'connessione', (e->>'timestamp')::timestamptz
FROM (SELECT :'ev'::jsonb AS e) x
WHERE e->>'session_id' IS NOT NULL
ON CONFLICT (session_id) DO NOTHING;

INSERT INTO events(event_id, timestamp_, trap_id, trap_type, event_type, source_ip, session_id,
                   honeytoken_id, chain_run_id, mitre_technique, fingerprint, details)
SELECT (e->>'event_id')::uuid, (e->>'timestamp')::timestamptz, e->>'trap_id', e->>'trap_type',
       e->>'event_type', e->>'source_ip', e->>'session_id', e->'honeytoken'->>'token_id',
       e->>'chain_run_id', e->>'mitre_technique', e->'fingerprint', COALESCE(e->'payload', '{}')
FROM (SELECT :'ev'::jsonb AS e) x;
COMMIT;

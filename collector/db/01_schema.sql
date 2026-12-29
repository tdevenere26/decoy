--RF2: Il sistema deve permettere di aggiungere un nuovo tipo di trappola scrivendo solo un plugin, 
--senza modificare il resto del codice.
--RF8: Il sistema deve generare un evento quando un honeytoken viene usato, indicando quale token e dove era stato piazzato.
--RS3: Il collettore deve accettare eventi solo dalle trappole autorizzate, ciascuna con un proprio token.
--RF11: Il sistema deve correlare gli eventi di trappole diverse in un unico allarme che ricostruisce il percorso dell’attaccante.
--RNF6: (Idoneitàfunzionale) Il sistema deve rilevare il 100% degli attacchi degli scenari e generarezero allarmi sul traffico legittimo.
--quale trappola ha scatenato l'evento, quando è avvenuto, IP di origine: 
--indirizzo di rete da cui arriva la connessione dell'attaccante verso l'esca; honeytoken usato, sessione.

--Eventi: li creano trappole diverse (proxy SSH, sito web, database esca) nello stesso momento, senza coordinarsi. Con un UUID nessuna deve chiedere un numero al collettore e non ci sono duplicati.
--Allarmi: li crea la correlazione. L'UUID non è strettamente necessario (un contatore andrebbe bene perché li genera un solo punto), ma è coerente con gli eventi e non rivela quanti allarmi ci sono stati.
--identificatori anonimi e generati in modo indipendente:

--Le trappole sono i posti dove l'attaccante può cadere, mandano eventi, se sono in running comunicano con il collettore; 
--UUID: identificatore generato da molti punti indipendenti, che nessuno deve leggere o digitare; quesrti sono UUID perché gli honeytoken sono le esche che lo fanno cadere; last_seen ti dice solo se i posti sono ancora in piedi.


CREATE TABLE traps(
	trap_id varchar(10) primary key,
	trap_type varchar(10) not null CONSTRAINT traps_trap_type_formato CHECK (trap_type ~ '^[a-z][a-z0-9]{1,9}$'), --web, ssh, db, git... solo il formato: un tipo nuovo non cambia lo schema (RF2)
	status varchar(10) NOT NULL DEFAULT 'stopped' CHECK (status IN ('stopped','running')),  --stopped o running
	last_seen timestamptz, 							--ultimo evento ricevuto
	last_signal timestamptz 							--ultima riga ricevuta, anche se non è un evento: dice se la trappola è viva (RF12)
);


CREATE TABLE honeytokens(
	honeytoken_id varchar(10) primary key,
	type text not null, --credenziale, link, segreto
	-- Il valore NON viene salvato in questo passo (catalogo senza segreti in chiaro): come
	-- conservarlo, e se in chiaro o come impronta, lo decide il passo 5 (generazione e revoca).
	value text,
	revoked boolean not null DEFAULT FALSE,
	placed_in varchar(50) not null, --dove è stato piazzato
	created_at TIMESTAMPTZ not null DEFAULT now()
);

--tocken associati ad ognuna delle 4 trappole con cui una trappola può comunicare con il collettore. Qui vengono salvati gli hash, RS3
CREATE TABLE trap_tokens (
	trap_id   varchar(10) PRIMARY KEY REFERENCES traps(trap_id),
	token_hash  varchar(70) NOT NULL,
	created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);


--l'allarme riunisce tutte le info sull'attacco, RF11
CREATE TABLE alarms(
	alarm_id UUID PRIMARY KEY, --generato dal collettore quando lo crea
	created_at TIMESTAMPTZ NOT NULL DEFAULT now(), --il db lo crea da solo: momento in cui il sistema ha riconosciuto l'attacco, non quello in cui è iniziato
	attacker_ip varchar(50), --ip di origine dell'attaccante, RF16
	path_ JSONB, --percorso dell'attaccante in ordine
	techniques JSONB, --Le tecniche MITRE ATT&CK (RF10), cioè i nomi standard con cui si classificano le azioni degli attaccanti
	--JSONB: perchè contengono liste di lunghezza variabile, più semplice da interrogare, formato valido anche per java ecc
	-- correlazione (passo 8 di Libera, RF11):
	opened_by varchar(25), --tipo dell'evento che ha aperto l'allarme (sql_injection, honeytoken_used...)
	first_event_at TIMESTAMPTZ, --primo evento del percorso
	last_event_at TIMESTAMPTZ, --ultimo evento: dopo 10 minuti di pausa lo stesso IP apre un allarme nuovo
	traps JSONB --esche toccate, in ordine di primo passaggio
);


--sessione: registro che raggruppa i fatti di una stessa connessione
CREATE TABLE sessions(
	session_id text primary key, --può essere anche UUID
	trap_id varchar(10) NOT NULL REFERENCES traps(trap_id), --su quale trappola è avvenuta la sessione
	source_ip varchar(20) NOT NULL, --ip da cui si è collegato l'attaccante, RF16
	ssh_banner varchar(255), --il banner SSH può arrivare a 255 caratteri (RFC 4253) --La stringa con cui il client SSH dell'attaccante si presenta, RF16
	user_agent text, --L'identificativo del programma usato (browser o strumento di attacco). Riguarda le sessioni web, quindi per SSH resta di solito vuoto, RF16	
	state_ varchar(20) NOT NULL, --connessione, autenticazione (login), sessione attiva (l'attaccante ha la shell), chiusura o timeout
	started_at timestamptz not null,
	ended_at timestamptz --se è vuoto significa che la sessione è ancora aperta
);

--events: registro dei singoli fatti, di tutto ciò che le trappole segnalano
CREATE TABLE events(
	seq BIGSERIAL UNIQUE,  --numero progressico che assegna il db a ogni riga inserita, ordine di arrivo (contatore)
	event_id UUID PRIMARY KEY, 
	timestamp_ TIMESTAMPTZ NOT NULL, --ora in cui il fatto è accaduto, decisa dalla trappola
	trap_id  varchar(10) NOT NULL REFERENCES traps(trap_id),
	trap_type varchar(10) not null,
	event_type varchar(25) not null,
	source_ip varchar(20) NOT NULL,
	session_id text REFERENCES sessions(session_id), --vuoto per web e db
	honeytoken_id varchar(10) REFERENCES honeytokens(honeytoken_id),
	chain_run_id   varchar(20), --a quale esecuzione di test appartiene l'evento, nel caso in cui l'attacco sia reale è null
	alarm_id  UUID REFERENCES alarms(alarm_id), --allarme a cui l'evento è stato collegato dalla correlazione, RF11
	mitre_technique varchar(15), --campo mitre_technique dello schema evento (es. T1552.001), RF10
	fingerprint JSONB, --campo fingerprint dello schema evento (user_agent, ssh_banner), RF16
	details JSONB NOT NULL, --dati specifici di quel tipo di evento
	prev_hash  varchar(70), --ogni evento salva l'hash di quello precedente
	hash  varchar(70), --impronta dell'evento ,catena d'integrità, RS6
	correlated boolean NOT NULL DEFAULT false --già esaminato dalla correlazione (con o senza allarme)
);


--indici e dati iniziali


CREATE INDEX idx_events_ts ON events(timestamp_); --velocizza le ricerche per orario
CREATE INDEX idx_events_session ON events(session_id);
CREATE INDEX idx_events_trap ON events(trap_id, timestamp_);
CREATE INDEX idx_events_da_correlare ON events(timestamp_) WHERE NOT correlated;
CREATE INDEX idx_events_alarm ON events(alarm_id);
CREATE INDEX idx_events_source ON events(source_ip, timestamp_);
CREATE INDEX idx_alarms_ip ON alarms(attacker_ip, last_event_at);

-- Dati iniziali: le quattro trappole (provvisorie, poi le gestirà il file YAML, RF1)
INSERT INTO traps(trap_id, trap_type, status) VALUES
	('web-01', 'web', 'stopped'),
	('ssh-01', 'ssh', 'stopped'),
	('db-01',  'db',  'stopped'),
	('git-01', 'git', 'stopped');

-- Catalogo iniziale degli honeytoken già piazzati nelle esche (README, "Honeytoken nelle esche").
-- I valori arrivano alle esche dal .env all'avvio; qui c'è solo dove sono stati piazzati.
INSERT INTO honeytokens(honeytoken_id, type, placed_in) VALUES
	('HT-01', 'credenziale', 'web-01:/documenti/accesso-db-backup.txt'),
	('HT-02', 'credenziale', 'git-01:infra/deploy-pipeline'),
	('HT-03', 'credenziale', 'ssh-01:/opt/backup/backup.conf'),
	('HT-04', 'credenziale', 'web-01:/documenti/accesso-server-backup.txt');

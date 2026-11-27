-- Database esca "gestionale": SOLO dati inventati.
-- Gli indirizzi email usano il dominio riservato .example (RFC 2606), che non esiste.

CREATE TABLE clienti (
    id              SERIAL PRIMARY KEY,
    ragione_sociale TEXT NOT NULL,
    citta           TEXT NOT NULL,
    partita_iva     TEXT NOT NULL,
    email           TEXT NOT NULL
);

CREATE TABLE ordini (
    id          SERIAL PRIMARY KEY,
    cliente_id  INTEGER NOT NULL REFERENCES clienti(id),
    data        DATE NOT NULL,
    importo     NUMERIC(10,2) NOT NULL,
    stato       TEXT NOT NULL
);

-- Gestione "legacy": password in chiaro. È voluto: è ciò che l'attaccante deve poter estrarre
-- con la SQL injection del pannello.
CREATE TABLE utenti_pannello (
    id        SERIAL PRIMARY KEY,
    username  TEXT NOT NULL UNIQUE,
    password  TEXT NOT NULL,
    ruolo     TEXT NOT NULL
);

INSERT INTO clienti (ragione_sociale, citta, partita_iva, email) VALUES
 ('Ferramenta Lupo S.n.c.',          'Bari',      '04811230721', 'amministrazione@ferramenta-lupo.example'),
 ('Edilnova Costruzioni S.r.l.',     'Molfetta',  '06322710726', 'info@edilnova.example'),
 ('Ottica Marinelli',                'Altamura',  '05190640728', 'ottica.marinelli@posta.example'),
 ('Caseificio Le Murge S.r.l.',      'Gravina',   '07045380720', 'ordini@lemurge.example'),
 ('Studio Tecnico Ventura',          'Monopoli',  '06988120725', 'studio@ventura-tecnico.example'),
 ('Autoricambi Del Sud S.p.A.',      'Modugno',   '03377910729', 'acquisti@autoricambidelsud.example'),
 ('Panificio San Nicola',            'Bari',      '05522860721', 'panificio.sannicola@posta.example'),
 ('Tipografia Levante S.r.l.',       'Bitonto',   '04463390722', 'commerciale@tipolevante.example'),
 ('Agriturismo Masseria Ulivo',      'Fasano',    '07714250728', 'prenotazioni@masseriaulivo.example'),
 ('Elettrica Adriatica S.r.l.',      'Trani',     '05867430724', 'ufficio@elettricaadriatica.example'),
 ('Farmacia Centrale Dott. Russo',   'Putignano', '06130570726', 'farmacia.russo@posta.example'),
 ('Logistica Puglia Trasporti',      'Bari',      '04298860723', 'operativo@pugliatrasporti.example');

INSERT INTO ordini (cliente_id, data, importo, stato) VALUES
 (1, '2026-10-02',  1240.50, 'consegnato'),
 (2, '2026-10-05', 18750.00, 'in lavorazione'),
 (3, '2026-10-09',   312.90, 'consegnato'),
 (4, '2026-10-14',  4420.00, 'fatturato'),
 (6, '2026-10-20',  2980.40, 'consegnato'),
 (8, '2026-10-28',   845.00, 'annullato'),
 (10,'2026-11-03',  6120.75, 'in lavorazione'),
 (12,'2026-11-11',  9300.00, 'fatturato'),
 (2, '2026-11-18',  7215.30, 'in lavorazione'),
 (5, '2026-11-21',   560.00, 'consegnato');

INSERT INTO utenti_pannello (username, password, ruolo) VALUES
 ('admin',      'Gestionale!2024', 'amministratore'),
 ('m.ventura',  'Ventura1978',     'contabilita'),
 ('l.caputo',   'Primavera26',     'magazzino');

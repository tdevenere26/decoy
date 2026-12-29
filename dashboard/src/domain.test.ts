import { describe as group, expect, it } from 'vitest'
import { describe, lanes, linkState, parse, steps, story, trapName, type DecoyEvent, type PathNode } from './domain'

const node = (trap: string, type: string, second: number, more: Partial<PathNode> = {}): PathNode => ({
  event_id: `${trap}-${type}-${second}`, timestamp: `2026-12-28T20:47:${String(second).padStart(2, '0')}Z`,
  trap_id: trap, event_type: type, source_ip: '172.19.0.6', honeytoken_id: null, ...more,
})
const event = (type: string, details: object, more: Partial<DecoyEvent> = {}): DecoyEvent => ({
  seq: 1, eventId: 'e', timestamp: '2026-12-28T20:47:00Z', trapId: 'ssh-01', eventType: type, sourceIp: '172.19.0.6',
  sessionId: null, honeytokenId: null, mitreTechnique: null, recording: null, details: JSON.stringify(details), ...more,
})
const pivot = [
  node('ssh-01', 'login_success', 7), node('ssh-01', 'ssh_session_state', 7), node('ssh-01', 'ssh_command', 8),
  node('db-01', 'honeytoken_used', 9, { source_ip: '172.19.0.3', honeytoken_id: 'HT-03' }),
]

group('percorso', () => {
  it('racconta esche, honeytoken e passaggio attraverso un\'altra esca', () => {
    const s = story('172.19.0.6', pivot)
    expect(s.summary).toBe('Ha attraversato 2 esche in 2 secondi: Server SSH e Database. Ha usato l\'honeytoken HT-03.')
    expect(s.pivot).toContain('172.19.0.3')
  })
  it('non parla di passaggi se gli eventi hanno tutti l\'indirizzo dell\'attaccante', () => {
    expect(story('172.19.0.6', [node('web-01', 'sql_injection', 1)]).pivot).toBe('')
  })
  it('mostra sempre le quattro esche, più quelle di tipo nuovo', () => {
    expect(lanes(['ssh-01', 'db-01', 'ssh-01'])).toEqual(['web-01', 'git-01', 'ssh-01', 'db-01'])
    expect(lanes(['ftp-01'])).toEqual(['web-01', 'git-01', 'ssh-01', 'db-01', 'ftp-01'])
    expect(trapName('ftp-01')).toBe('ftp-01')
  })
  it('un percorso vuoto non dà errore', () => {
    expect(story(null, []).summary).toBe('Percorso non disponibile.')
    expect(steps([])).toEqual([])
  })
})

group('tappe', () => {
  let seq = 0
  const at = (second: number, type: string, details: object, more: Partial<DecoyEvent> = {}) => event(type, details, {
    seq: ++seq, eventId: `e${seq}`, timestamp: `2026-12-28T20:47:${String(second).padStart(2, '0')}Z`, ...more })
  const texts = (events: DecoyEvent[]) => steps(events).map(s => (s.code ? `${s.action} ${s.code}` : s.action))

  it('catena D: comandi veri, un solo accesso, honeytoken sul database', () => {
    const session = (second: number, command: string) => [
      at(second, 'login_success', { username: 'admin' }), at(second, 'ssh_session_state', { state: 'aperta', command }),
      at(second, 'ssh_command', { source_type: 'ssh.output', text: 'risposta' }), at(second, 'ssh_session_state', { state: 'chiusa' })]
    const events = [...session(1, 'cat ~/notes.txt'), ...session(2, 'cat /opt/backup/backup.conf'),
      ...session(3, "PGPASSWORD='x y' psql -h db"), at(4, 'honeytoken_used', { role: 'backup_job' }, { trapId: 'db-01', honeytokenId: 'HT-03' })]
    expect(texts(events)).toEqual(['entra come admin', 'esegue cat ~/notes.txt', 'esegue cat /opt/backup/backup.conf',
      'esegue psql -h db', 'usa HT-03 come backup_job'])
    expect(steps(events).map(s => s.honeytoken)).toEqual([null, null, null, null, 'HT-03'])
  })
  it('riunisce le ripetizioni di seguito, ma non quelle su esche diverse', () => {
    const wrong = (second: number, trapId: string) => at(second, 'login_attempt', { username: 'root' }, { trapId })
    expect(texts([wrong(1, 'ssh-01'), wrong(2, 'ssh-01'), wrong(3, 'ssh-01'), wrong(4, 'web-01')]))
      .toEqual(['sbaglia la password 3 volte', 'sbaglia la password'])
  })
  it('mette in ordine di tempo, e di arrivo a parità di tempo', () => {
    const second = at(5, 'page_view', { path: '/b' })
    const first = at(5, 'login_success', { username: 'deploy' })
    second.seq = 20; first.seq = 10
    expect(texts([second, at(9, 'db_connection', { role: 'x' }), first])).toEqual(['entra come deploy', 'visita /b', 'si collega come x'])
  })
  it('un secondo utente sulla stessa esca è una tappa nuova', () => {
    expect(texts([at(1, 'login_success', { username: 'a' }), at(2, 'login_success', { username: 'b' }), at(3, 'login_success', { username: 'a' })]))
      .toEqual(['entra come a', 'entra come b'])
  })
  it('un comando fatto solo di variabili o di un tipo sconosciuto si mostra lo stesso', () => {
    expect(texts([at(1, 'ssh_session_state', { state: 'aperta', command: 'A=1' }), at(2, 'nuovo_tipo', {})])).toEqual(['esegue A=1', 'nuovo_tipo'])
  })
})

group('eventi', () => {
  it('distingue comando, risposta e testo digitato', () => {
    expect(describe(event('ssh_session_state', { state: 'aperta', command: 'id' }))).toEqual({ title: 'Comando eseguito', code: 'id' })
    expect(describe(event('ssh_command', { source_type: 'ssh.output', text: 'root' }))).toEqual({ title: 'Risposta dell\'esca', code: 'root' })
    expect(describe(event('ssh_command', { source_type: 'ssh.input', text: 'ls' })).title).toBe('Digitato dall\'attaccante')
  })
  it('dice dove è avvenuta la SQL injection', () => {
    expect(describe(event('sql_injection', { q: '\' OR 1=1' })).title).toBe('SQL injection nella ricerca')
    expect(describe(event('sql_injection', { username: 'admin\' --' })).title).toBe('SQL injection nel login')
    expect(describe(event('sql_injection', { username: 'a', password_injection: true }))).toEqual({ title: 'SQL injection nella password' })
  })
  it('un tipo sconosciuto e dettagli non leggibili si mostrano lo stesso', () => {
    expect(describe({ ...event('nuovo_tipo', {}), details: '{rotto' }).title).toBe('nuovo_tipo')
    expect(parse('{rotto', [])).toEqual([])
    expect(parse('null', [])).toEqual([])
  })
})

group('Stato in testata', () => {
  const trap = (trapId: string, status = 'running') => ({ trapId, trapType: 'x', status, lastSeen: null })
  it('verde solo se la dashboard è collegata e tutte le esche danno segnale', () => {
    expect(linkState('', true, [trap('ssh-01'), trap('git-01')])).toEqual({ text: 'In ascolto', down: false })
    expect(linkState('', true, null)).toEqual({ text: 'In ascolto', down: false })
    expect(linkState('', false, null)).toEqual({ text: 'Collegamento…', down: false })
    expect(linkState('errore', true, [trap('git-01', 'stopped')])).toEqual({ text: 'Non collegata', down: true })
  })
  it('conta le esche senza segnale', () => {
    expect(linkState('', true, [trap('ssh-01'), trap('git-01', 'stopped')])).toEqual({ text: '1 esca senza segnale', down: true })
    expect(linkState('', true, [trap('ssh-01', 'stopped'), trap('git-01', 'stopped')])).toEqual({ text: '2 esche senza segnale', down: true })
  })
})

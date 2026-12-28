import { describe as group, expect, it } from 'vitest'
import { describe, lanes, parse, stops, story, trapName, type DecoyEvent, type PathNode } from './domain'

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
  it('toglie i cambi di stato e riunisce le azioni uguali di seguito', () => {
    const tries = [1, 2, 3].map(s => node('ssh-01', 'login_attempt', s))
    expect(stops([...tries, ...pivot]).map(s => [s.event_type, s.count])).toEqual(
      [['login_attempt', 3], ['login_success', 1], ['ssh_command', 1], ['honeytoken_used', 1]])
  })
  it('mostra sempre le quattro esche, più quelle di tipo nuovo', () => {
    expect(lanes(pivot)).toEqual(['web-01', 'git-01', 'ssh-01', 'db-01'])
    expect(lanes([node('ftp-01', 'login_attempt', 1)])).toEqual(['web-01', 'git-01', 'ssh-01', 'db-01', 'ftp-01'])
    expect(trapName('ftp-01')).toBe('ftp-01')
  })
  it('un percorso vuoto non dà errore', () => {
    expect(story(null, []).summary).toBe('Percorso non disponibile.')
    expect(stops([])).toEqual([])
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

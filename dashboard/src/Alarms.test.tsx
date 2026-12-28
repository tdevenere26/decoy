import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { AlarmCard } from './Alarms'
import { EventList } from './EventList'
import type { PathNode } from './domain'

const path: PathNode[] = [
  { event_id: '1', timestamp: '2026-12-28T20:47:07Z', trap_id: 'ssh-01', event_type: 'login_success', source_ip: '10.0.0.6', honeytoken_id: null },
  { event_id: '2', timestamp: '2026-12-28T20:47:09Z', trap_id: 'db-01', event_type: 'honeytoken_used', source_ip: '10.0.0.3', honeytoken_id: 'HT-03' },
]
const card = (p: string | null, ip = '10.0.0.6') => renderToStaticMarkup(
  <AlarmCard fresh={false} onReplay={() => {}} alarm={{
    alarmId: 'a', createdAt: '2026-12-28T20:47:19Z', attackerIp: ip, path: p, techniques: '["T1078"]' }} />)

describe('Allarme', () => {
  it('mostra attaccante, percorso, honeytoken e tecnica con il nome', () => {
    const html = card(JSON.stringify(path))
    expect(html).toContain('Attacco da 10.0.0.6')
    expect(html).toContain('Percorso: Server SSH, Accesso riuscito; Database, Honeytoken usato HT-03')
    expect(html).toContain('Accesso con credenziali valide')
    expect(html.match(/<polygon/g)).toHaveLength(1)
  })
  it('un percorso mancante non rompe la pagina', () => {
    expect(card(null)).toContain('Percorso non disponibile.')
  })
})

describe('Eventi', () => {
  it('il testo dell\'attaccante resta testo (RS2)', () => {
    const html = renderToStaticMarkup(<EventList onReplay={() => {}} events={[{
      seq: 1, eventId: 'e', timestamp: '2026-12-28T20:47:00Z', trapId: 'web-01', eventType: 'sql_injection',
      sourceIp: '10.0.0.6', sessionId: null, honeytokenId: null, mitreTechnique: 'T1190', recording: null,
      details: JSON.stringify({ q: '<img src=x onerror=alert(1)>\'' }) }]} />)
    expect(html).not.toContain('<img')
    expect(html).toContain('&lt;img')
  })
})

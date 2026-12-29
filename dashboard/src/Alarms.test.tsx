import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { Alarms, OtherAlarms } from './Alarms'
import { EventList } from './EventList'
import { TrapStatus } from './Pages'
import { Track } from './Track'
import type { Alarm, PathNode, Step } from './domain'

const path: PathNode[] = [
  { event_id: '1', timestamp: '2026-12-28T20:47:07Z', trap_id: 'ssh-01', event_type: 'login_success', source_ip: '10.0.0.6', honeytoken_id: null },
  { event_id: '2', timestamp: '2026-12-28T20:47:09Z', trap_id: 'db-01', event_type: 'honeytoken_used', source_ip: '10.0.0.3', honeytoken_id: 'HT-03' },
]
const alarm = (id: string, p: string | null = JSON.stringify(path)): Alarm =>
  ({ alarmId: id, createdAt: '2026-12-28T20:47:19Z', attackerIp: '10.0.0.6', path: p, techniques: '["T1078"]' })
const way: Step[] = [
  { id: '1', timestamp: path[0].timestamp, trapId: 'ssh-01', action: 'esegue', code: '<img src=x onerror=alert(1)>', honeytoken: null },
  { id: '2', timestamp: path[1].timestamp, trapId: 'db-01', action: 'usa HT-03', honeytoken: 'HT-03' },
]

describe('Allarmi', () => {
  it('il primo della lista è in primo piano, gli altri sotto', () => {
    const html = renderToStaticMarkup(<Alarms alarms={[alarm('a'), alarm('b')]} onReplay={() => {}} />)
    expect(html.match(/<h2>Attacco da 10\.0\.0\.6/g)).toHaveLength(1)
    expect(html).toContain('Accesso con credenziali valide')
    expect(html.match(/>Apri</g)).toHaveLength(1)
  })
  it('senza allarmi mostra le esche in attesa', () => {
    const html = renderToStaticMarkup(<Alarms alarms={[]} onReplay={() => {}} />)
    expect(html).toContain('Nessun attacco riconosciuto')
    expect(html).toContain('Pannello web')
  })
  it('un percorso mancante non rompe la pagina', () => {
    expect(renderToStaticMarkup(<Alarms alarms={[alarm('a', null)]} onReplay={() => {}} />)).toContain('Percorso non disponibile.')
    expect(renderToStaticMarkup(<OtherAlarms alarms={[alarm('a', '{rotto')]} onOpen={() => {}} />)).toContain('10.0.0.6')
  })
})

describe('Percorso', () => {
  it('un esagono per ogni honeytoken e testo dell\'attaccante mai interpretato (RS2)', () => {
    const html = renderToStaticMarkup(<Track steps={way} shown={2} />)
    expect(html.match(/<polygon/g)).toHaveLength(1)
    expect(html).not.toContain('<img')
    expect(html).not.toContain('waiting')
  })
  it('durante la riproduzione le tappe successive sono in attesa', () => {
    const html = renderToStaticMarkup(<Track steps={way} shown={1} />)
    expect(html).toContain('<li class="waiting"')
    expect(html).toContain('class="route waiting"')
  })
})

describe('Percorso più largo della finestra', () => {
  const long = (n: number): Step[] => Array.from({ length: n }, (_, i) => ({ ...way[1], id: String(i) }))
  it('dice quante azioni restano fuori dallo schermo', () => {
    // 860 punti di spazio, 122 per azione: di 10 azioni se ne vedono 7
    const html = renderToStaticMarkup(<Track steps={long(10)} shown={10} />)
    expect(html).toContain('Azioni successive (3)')
    expect(html).toContain('Azioni precedenti (0)')
  })
  it('se entra tutto non compaiono pulsanti', () => {
    expect(renderToStaticMarkup(<Track steps={long(7)} shown={7} />)).not.toContain('Azioni successive')
  })
})

describe('Stato delle esche', () => {
  it('un\'esca senza segnale si distingue da una attiva', () => {
    expect(renderToStaticMarkup(<TrapStatus status="running" />)).toBe('<span class="state">Attiva</span>')
    expect(renderToStaticMarkup(<TrapStatus status="stopped" />)).toBe('<span class="state state-down">Nessun segnale</span>')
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

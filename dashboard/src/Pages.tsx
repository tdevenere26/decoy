import { useEffect, useState } from 'react'
import { usePolling } from './api'
import { byTrap, day, techniqueName, time, trapName, type DecoyEvent, type Stat, type Token, type Trap } from './domain'
import { EventList } from './EventList'
import { TrapIcon } from './Icons'

function Status({ error, loading }: { error: string; loading: boolean }) {
  if (error) return <p role="alert" className="error">{error}</p>
  return loading ? <p className="loading">Carico i dati…</p> : null
}

export function Events({ onReplay }: { onReplay: (recording: string) => void }) {
  const { data, error } = usePolling<DecoyEvent[]>('/api/events')
  const [live, setLive] = useState<DecoyEvent[]>([])
  const [trap, setTrap] = useState('')

  // Gli eventi nuovi arrivano subito (SSE); se il flusso cade, li riporta comunque la rilettura.
  useEffect(() => {
    const source = new EventSource('/api/stream')
    source.onmessage = m => {
      const event = JSON.parse(m.data as string) as DecoyEvent
      setLive(old => [event, ...old].slice(0, 200))
    }
    return () => source.close()
  }, [])

  const known = new Set(data?.map(e => e.eventId))
  const all = [...live.filter((e, i) => !known.has(e.eventId) && live.findIndex(o => o.eventId === e.eventId) === i), ...(data ?? [])]
    .sort((a, b) => b.seq - a.seq).slice(0, 200)
  const traps = [...new Set(all.map(e => e.trapId))].sort(byTrap)
  const shown = trap ? all.filter(e => e.trapId === trap) : all
  return (
    <>
      <Status error={error} loading={!data} />
      {data && !all.length && <p className="empty">Nessun evento. Ogni contatto con un'esca compare qui entro pochi secondi.</p>}
      {all.length > 0 && (
        <>
          <label className="filter">
            Esca{' '}
            <select value={trap} onChange={e => setTrap(e.target.value)}>
              <option value="">Tutte</option>
              {traps.map(t => <option key={t} value={t}>{trapName(t)}</option>)}
            </select>
          </label>
          <EventList events={shown} onReplay={onReplay} />
        </>
      )}
    </>
  )
}

export function TrapStatus({ status }: { status: string }) {
  return status === 'running'
    ? <span className="state">Attiva</span>
    : <span className="state state-down">Nessun segnale</span>
}

export function Traps() {
  const traps = usePolling<Trap[]>('/api/traps')
  const stats = usePolling<Stat[]>('/api/stats')
  return (
    <>
      <Status error={traps.error || stats.error} loading={!traps.data} />
      {traps.data && (
        <div className="scroll">
          <table>
            <thead><tr><th>Esca</th><th>Stato</th><th className="num">Interazioni</th><th>Tecniche più viste</th><th>Ultimo evento</th></tr></thead>
            <tbody>
              {[...traps.data].sort((a, b) => byTrap(a.trapId, b.trapId)).map(t => {
                const s = stats.data?.find(x => x.trapId === t.trapId)
                const top = s?.topTechniques ? s.topTechniques.split(', ') : []
                return (
                  <tr key={t.trapId}>
                    <td><span className="trap"><TrapIcon trapId={t.trapId} /><b>{trapName(t.trapId)}</b> <span className="id">{t.trapId}</span></span></td>
                    <td><TrapStatus status={t.status} /></td>
                    <td className="num">{s?.interactions ?? '-'}</td>
                    <td>{top.map(x => <div key={x}><b>{x}</b> {techniqueName(x)}</div>)}</td>
                    <td>{t.lastSeen ? `${day(t.lastSeen)}, ${time(t.lastSeen)}` : 'Mai'}</td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      )}
    </>
  )
}

export function Tokens() {
  const { data, error } = usePolling<Token[]>('/api/tokens')
  return (
    <>
      <Status error={error} loading={!data} />
      {data && (
        <div className="scroll">
          <table>
            <thead><tr><th>Honeytoken</th><th>Tipo</th><th>Dove lo trova l'attaccante</th><th>Stato</th></tr></thead>
            <tbody>
              {data.map(t => {
                const [trap, ...rest] = t.placedIn.split(':')
                return (
                  <tr key={t.tokenId}>
                    <td><span className="token">{t.tokenId}</span></td>
                    <td>{t.type}</td>
                    <td>{rest.length ? <span className="trap"><TrapIcon trapId={trap} />{trapName(trap)} <code>{rest.join(':')}</code></span> : t.placedIn}</td>
                    <td>{t.revoked ? 'Revocato' : 'Attivo'}</td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      )}
    </>
  )
}

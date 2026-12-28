import { useEffect, useRef, useState } from 'react'
import { usePolling } from './api'
import {
  day, parse, steps, story, techniqueName, time, trapName, usedTokens, visitedTraps,
  type Alarm, type DecoyEvent, type PathNode,
} from './domain'
import { EventList } from './EventList'
import { TrapIcon } from './Icons'
import { Track } from './Track'

type OnReplay = (recording: string) => void
const STEP_MS = 1100

export function Alarms({ alarms, onReplay }: { alarms: Alarm[]; onReplay: OnReplay }) {
  // gli allarmi già presenti all'apertura della pagina non sono "nuovi"
  const known = useRef(new Set(alarms.map(a => a.alarmId)))
  const [chosen, setChosen] = useState<string | null>(null)
  // un allarme si disegna da solo una volta: riaprirlo mostra subito il percorso intero
  useEffect(() => { alarms.forEach(a => known.current.add(a.alarmId)) }, [alarms])
  if (!alarms.length) {
    return (
      <section className="stage">
        <div className="page">
          <h2>Nessun attacco riconosciuto</h2>
          <p className="story">Quando qualcuno tocca un'esca, qui compare il suo percorso.</p>
          <Track steps={[]} shown={0} />
        </div>
      </section>
    )
  }
  const main = alarms.find(a => a.alarmId === chosen) ?? alarms[0]
  const others = alarms.filter(a => a !== main)
  const open = (id: string | null) => {
    setChosen(id)
    window.scrollTo({ top: 0 })
  }
  return (
    <>
      <MainAlarm key={main.alarmId} alarm={main} fresh={!known.current.has(main.alarmId)} onReplay={onReplay}
        onLatest={main === alarms[0] ? undefined : () => open(null)} />
      {others.length > 0 && <OtherAlarms alarms={others} onOpen={open} />}
    </>
  )
}

export function MainAlarm({ alarm, fresh, onReplay, onLatest }: {
  alarm: Alarm; fresh: boolean; onReplay: OnReplay; onLatest?: () => void
}) {
  const { data, error } = usePolling<Alarm & { events: DecoyEvent[] }>(`/api/alarms/${encodeURIComponent(alarm.alarmId)}`)
  const [showEvents, setShowEvents] = useState(false)
  // null: percorso intero; un numero: riproduzione arrivata a quella tappa
  const [playing, setPlaying] = useState<number | null>(
    () => (fresh && !window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 0 : null))

  const current = data ?? alarm
  const path = parse<PathNode[]>(current.path, [])
  const techniques = parse<string[]>(current.techniques, [])
  const { summary, pivot } = story(current.attackerIp, path)
  const all = data ? steps(data.events) : []
  const total = all.length

  useEffect(() => {
    if (playing === null || !total) return
    const timer = setTimeout(() => setPlaying(playing < total ? playing + 1 : null), playing === 0 ? 300 : STEP_MS)
    return () => clearTimeout(timer)
  }, [playing, total])

  const count = data?.events.length ?? path.length
  return (
    <>
      <section className="stage" aria-label="Attacco in primo piano">
        <div className="page">
          <header>
            <h2>Attacco da {current.attackerIp ?? 'indirizzo sconosciuto'}</h2>
            <time dateTime={current.createdAt}>{day(current.createdAt)}, {time(current.createdAt)}</time>
          </header>
          <p className="story">{summary}</p>
          {pivot && <p className="pivot">{pivot}</p>}
          {error && !data && <p role="alert" className="error">{error}</p>}
          <Track steps={all} shown={playing ?? total} />
          {techniques.length > 0 && (
            <ul className="techniques" aria-label="Tecniche MITRE ATT&CK">
              {techniques.map(t => <li key={t}><b>{t}</b> {techniqueName(t)}</li>)}
            </ul>
          )}
          <div className="controls">
            <button className="primary" disabled={!total} onClick={() => setPlaying(playing === null ? 0 : null)}>
              {playing === null ? 'Rivedi l\'attacco' : 'Mostra tutto'}
            </button>
            <button aria-expanded={showEvents} onClick={() => setShowEvents(!showEvents)}>
              {showEvents ? 'Nascondi gli eventi' : count === 1 ? 'Mostra l\'evento' : `Mostra i ${count} eventi`}
            </button>
            {onLatest && <button onClick={onLatest}>Torna all'ultimo attacco</button>}
          </div>
        </div>
      </section>
      {showEvents && data && (
        <section className="page block">
          <h2>Eventi dell'attacco</h2>
          <EventList events={data.events} onReplay={onReplay} />
        </section>
      )}
    </>
  )
}

export function OtherAlarms({ alarms, onOpen }: { alarms: Alarm[]; onOpen: (id: string) => void }) {
  return (
    <section className="page block">
      <h2>Altri attacchi</h2>
      <div className="scroll">
        <table>
          <thead><tr><th>Quando</th><th>Attaccante</th><th>Esche attraversate</th><th>Honeytoken usati</th><th><span className="hidden">Azioni</span></th></tr></thead>
          <tbody>
            {alarms.map(a => {
              const path = parse<PathNode[]>(a.path, [])
              const when = `${day(a.createdAt)}, ${time(a.createdAt)}`
              return (
                <tr key={a.alarmId}>
                  <td className="when">{when}</td>
                  <td className="when"><b>{a.attackerIp ?? 'Sconosciuto'}</b></td>
                  <td>
                    <span className="traps">
                      {visitedTraps(path).map(t => <span key={t} className="trap"><TrapIcon trapId={t} />{trapName(t)}</span>)}
                    </span>
                  </td>
                  <td>{usedTokens(path).map(t => <span key={t} className="token">{t}</span>)}</td>
                  <td className="last"><button aria-label={`Apri l'attacco del ${when}`} onClick={() => onOpen(a.alarmId)}>Apri</button></td>
                </tr>
              )
            })}
          </tbody>
        </table>
      </div>
    </section>
  )
}

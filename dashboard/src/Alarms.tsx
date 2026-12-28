import { useRef, useState } from 'react'
import { usePolling } from './api'
import { day, parse, story, techniqueName, time, type Alarm, type DecoyEvent, type PathNode } from './domain'
import { EventList } from './EventList'
import { Track } from './Track'

type OnReplay = (recording: string) => void

export function Alarms({ alarms, onReplay }: { alarms: Alarm[]; onReplay: OnReplay }) {
  // gli allarmi già presenti all'apertura della pagina non sono "nuovi"
  const known = useRef(new Set(alarms.map(a => a.alarmId)))
  if (!alarms.length) {
    return (
      <p className="empty">
        Nessun attacco riconosciuto. Quando qualcuno tocca un'esca, qui compare il suo percorso.
      </p>
    )
  }
  return (
    <div className="alarms">
      {alarms.map(a => <AlarmCard key={a.alarmId} alarm={a} fresh={!known.current.has(a.alarmId)} onReplay={onReplay} />)}
    </div>
  )
}

export function AlarmCard({ alarm, fresh, onReplay }: { alarm: Alarm; fresh: boolean; onReplay: OnReplay }) {
  const [open, setOpen] = useState(false)
  const path = parse<PathNode[]>(alarm.path, [])
  const techniques = parse<string[]>(alarm.techniques, [])
  const { summary, pivot } = story(alarm.attackerIp, path)
  const panel = `eventi-${alarm.alarmId}`
  return (
    <article className="alarm">
      <header>
        <h2>Attacco da {alarm.attackerIp ?? 'indirizzo sconosciuto'}</h2>
        <time dateTime={alarm.createdAt}>{day(alarm.createdAt)}, {time(alarm.createdAt)}</time>
      </header>
      <p className="story">{summary}</p>
      {pivot && <p className="pivot">{pivot}</p>}
      <Track path={path} fresh={fresh} />
      {techniques.length > 0 && (
        <ul className="techniques" aria-label="Tecniche MITRE ATT&CK">
          {techniques.map(t => <li key={t}><b>{t}</b> {techniqueName(t)}</li>)}
        </ul>
      )}
      <button className="more" aria-expanded={open} aria-controls={panel} onClick={() => setOpen(!open)}>
        {open ? 'Nascondi gli eventi' : `Mostra ${path.length === 1 ? "l'evento" : `i ${path.length} eventi`}`}
      </button>
      <div id={panel}>{open && <AlarmEvents id={alarm.alarmId} onReplay={onReplay} />}</div>
    </article>
  )
}

function AlarmEvents({ id, onReplay }: { id: string; onReplay: OnReplay }) {
  const { data, error } = usePolling<{ events: DecoyEvent[] }>(`/api/alarms/${encodeURIComponent(id)}`)
  if (error) return <p role="alert" className="error">{error}</p>
  return data ? <EventList events={data.events} onReplay={onReplay} /> : <p className="loading">Carico gli eventi…</p>
}

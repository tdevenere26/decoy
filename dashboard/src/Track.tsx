import { Fragment, useLayoutEffect, useRef, useState } from 'react'
import { lanes, time, trapName, type Step } from './domain'
import { TrapIcon } from './Icons'

const LANE = 58
const MIN_STEP = 122
const MAX_STEP = 245

const hexagon = (x: number, y: number, r: number) =>
  Array.from({ length: 6 }, (_, i) => {
    const a = (Math.PI / 3) * i - Math.PI / 2
    return `${(x + r * Math.cos(a)).toFixed(1)},${(y + r * Math.sin(a)).toFixed(1)}`
  }).join(' ')

/** Un percorso lungo va a capo dopo una barra, non in mezzo a un nome. */
const breakable = (text: string) =>
  text.split(/(?<=\/)/).map((part, i) => <Fragment key={i}>{i > 0 && <wbr />}{part}</Fragment>)

/** L'id dell'honeytoken non si spezza a fine riga ("HT-" e "03"). */
function whole(text: string, token: string | null) {
  const at = token ? text.indexOf(token) : -1
  return token && at >= 0
    ? <>{text.slice(0, at)}<span className="nowrap">{token}</span>{text.slice(at + token.length)}</>
    : text
}

/**
 * Il percorso dell'attaccante: una riga per ogni esca, un punto per ogni azione in ordine di tempo,
 * un esagono dove usa un honeytoken. Sotto ogni punto c'è scritto che cosa fa. Si vedono le prime
 * "shown" tappe: durante la riproduzione crescono una alla volta. Senza tappe restano le sole esche.
 */
export function Track({ steps, shown }: { steps: Step[]; shown: number }) {
  const area = useRef<HTMLDivElement>(null)
  const [room, setRoom] = useState(860)
  const [left, setLeft] = useState(0)
  useLayoutEffect(() => {
    const el = area.current
    if (!el) return
    const measure = () => setRoom(el.clientWidth)
    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(el)
    return () => observer.disconnect()
  }, [])

  const step = Math.max(MIN_STEP, Math.min(MAX_STEP, Math.floor(room / Math.max(1, steps.length))))
  const width = Math.max(room, step * steps.length)

  // la tappa in corso resta visibile anche quando il percorso è più largo dello schermo
  useLayoutEffect(() => {
    if (shown < steps.length || shown === 0) area.current?.scrollTo({ left: step * shown - room / 2 })
  }, [shown, steps.length, step, room])

  const rows = lanes(steps.map(s => s.trapId))
  const visited = new Set(steps.slice(0, shown).map(s => s.trapId))
  const height = LANE * rows.length
  const x = (i: number) => step * (i + 0.5)
  const y = (trap: string) => LANE * (rows.indexOf(trap) + 0.5)
  const curve = (i: number) => {
    const [from, to, mid] = [steps[i - 1], steps[i], step * i]
    return `M${x(i - 1)} ${y(from.trapId)}C${mid} ${y(from.trapId)} ${mid} ${y(to.trapId)} ${x(i)} ${y(to.trapId)}`
  }

  // le azioni disegnate fuori dalla parte visibile: chi guarda deve sapere che ci sono
  const drawn = steps.slice(0, shown).map((_, i) => x(i))
  const before = drawn.filter(at => at < left).length
  const after = drawn.filter(at => at > left + room).length
  const move = (by: number) => area.current?.scrollBy({ left: by * Math.max(step, room - step) })

  return (
    <div className="track">
      <ul className="lanes" aria-label="Esche">
        {rows.map(trap => (
          <li key={trap} className={visited.has(trap) ? 'visited' : undefined}>
            <TrapIcon trapId={trap} /><span>{trapName(trap)}</span>
          </li>
        ))}
      </ul>
      <div className="chart" ref={area} onScroll={e => setLeft(e.currentTarget.scrollLeft)} tabIndex={steps.length ? 0 : undefined} role="group" aria-label="Percorso dell'attaccante">
        <svg width={width} height={height} viewBox={`0 0 ${width} ${height}`} aria-hidden="true">
          {rows.map(trap => <line key={trap} className="lane" x1={0} x2={width} y1={y(trap)} y2={y(trap)} />)}
          {steps.map((s, i) => (
            <line key={s.id} className={i < shown ? 'guide' : 'guide waiting'} x1={x(i)} x2={x(i)} y1={y(s.trapId)} y2={height} />
          ))}
          {steps.slice(1).map((s, i) => (
            <path key={s.id} className={i + 1 < shown ? 'route' : 'route waiting'} d={curve(i + 1)} pathLength={1} />
          ))}
          {steps.map((s, i) => (
            <g key={s.id} className={i < shown ? 'stop' : 'stop waiting'}>
              {s.honeytoken
                ? <polygon points={hexagon(x(i), y(s.trapId), 17)} />
                : <circle cx={x(i)} cy={y(s.trapId)} r={8} />}
            </g>
          ))}
        </svg>
        <ol style={{ gridTemplateColumns: `repeat(${steps.length}, ${step}px)` }}>
          {steps.map((s, i) => (
            <li key={s.id} className={i < shown ? undefined : 'waiting'}>
              <time dateTime={s.timestamp}>{time(s.timestamp)}</time>
              <span className="hidden">{trapName(s.trapId)}: </span>
              <span className={s.honeytoken ? 'action with-honey' : 'action'}>{whole(s.action, s.honeytoken)}</span>
              {s.code && <code title={s.code}>{breakable(s.code)}</code>}
            </li>
          ))}
        </ol>
      </div>
      {width > room && (
        <div className="more">
          <button disabled={!before} onClick={() => move(-1)}>Azioni precedenti ({before})</button>
          <button disabled={!after} onClick={() => move(1)}>Azioni successive ({after})</button>
        </div>
      )}
    </div>
  )
}

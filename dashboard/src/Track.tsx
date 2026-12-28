import { eventName, lanes, stops, time, trapName, type PathNode } from './domain'

const LEFT = 128
const LANE = 38
const TOP = 14

const hexagon = (x: number, y: number, r: number) =>
  Array.from({ length: 6 }, (_, i) => {
    const a = (Math.PI / 3) * i - Math.PI / 2
    return `${(x + r * Math.cos(a)).toFixed(1)},${(y + r * Math.sin(a)).toFixed(1)}`
  }).join(' ')

/**
 * Il percorso dell'attaccante: una corsia per ogni esca, una tappa per ogni azione in ordine di
 * tempo, un esagono dove ha usato un honeytoken. Con "fresh" la linea si disegna una volta sola.
 */
export function Track({ path, fresh = false }: { path: PathNode[]; fresh?: boolean }) {
  const points = stops(path)
  if (!points.length) return null
  const rows = lanes(path)
  const step = Math.min(120, Math.max(56, 680 / points.length))
  const width = LEFT + step * points.length + 24
  const height = TOP + LANE * rows.length + 34
  const x = (i: number) => LEFT + step * (i + 0.5)
  const y = (trap: string) => TOP + LANE * rows.indexOf(trap) + LANE / 2
  // si cambia corsia con una curva a metà strada tra due tappe
  const line = points.map((p, i) => {
    if (i === 0) return `M${x(0)} ${y(p.trap_id)}`
    const mid = (x(i - 1) + x(i)) / 2
    return `C${mid} ${y(points[i - 1].trap_id)} ${mid} ${y(p.trap_id)} ${x(i)} ${y(p.trap_id)}`
  }).join(' ')
  const spoken = points.map(p =>
    `${trapName(p.trap_id)}, ${eventName(p.event_type)}${p.honeytoken_id ? ` ${p.honeytoken_id}` : ''}`).join('; ')

  return (
    <div className="track" tabIndex={0} role="group" aria-label="Percorso dell'attaccante, scorrevole">
      <svg width={width} height={height} viewBox={`0 0 ${width} ${height}`} role="img" aria-label={`Percorso: ${spoken}`}>
        {rows.map(trap => {
          const visited = path.some(n => n.trap_id === trap)
          return (
            <g key={trap} className={visited ? 'lane lane-visited' : 'lane'}>
              <text x={0} y={y(trap) + 5}>{trapName(trap)}</text>
              <line x1={LEFT} x2={width - 8} y1={y(trap)} y2={y(trap)} />
            </g>
          )
        })}
        <path className={fresh ? 'route route-fresh' : 'route'} d={line} pathLength={1} />
        {points.map((p, i) => (
          <g key={p.event_id} className="stop">
            <title>{`${time(p.timestamp)} ${eventName(p.event_type)}${p.count > 1 ? ` (${p.count} volte)` : ''}, da ${p.source_ip}`}</title>
            {p.event_type === 'honeytoken_used'
              ? (
                <>
                  <polygon points={hexagon(x(i), y(p.trap_id), 12)} />
                  <text className="stop-token" x={x(i)} y={y(p.trap_id) + 28}>{p.honeytoken_id}</text>
                </>
              )
              : <circle cx={x(i)} cy={y(p.trap_id)} r={6} />}
            {p.count > 1 && <text className="stop-count" x={x(i)} y={y(p.trap_id) - 11}>{p.count} volte</text>}
          </g>
        ))}
        <text className="clock" x={x(0)} y={height - 4}>{time(points[0].timestamp)}</text>
        {points.length > 1
          && <text className="clock" x={x(points.length - 1)} y={height - 4}>{time(points[points.length - 1].timestamp)}</text>}
      </svg>
    </div>
  )
}

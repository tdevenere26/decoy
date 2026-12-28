import { useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { Replay, type Frame } from './Replay'

type Row = Record<string, unknown>


const PAGES = { events: 'Eventi', alarms: 'Allarmi', traps: 'Trappole', stats: 'Riepilogo', tokens: 'Token' } as const
type Page = keyof typeof PAGES

async function getJson<T>(url: string): Promise<T> {
  const r = await fetch(url)
  if (!r.ok) throw new Error(`HTTP ${r.status}`)
  return r.json() as Promise<T>
}

function App() {
  const [page, setPage] = useState<Page>('events')
  const [rows, setRows] = useState<Row[]>([])
  const [frames, setFrames] = useState<Frame[] | null>(null)
  const [error, setError] = useState('')

  useEffect(() => {
    let active = true
    setRows([])
    const load = () =>
      getJson<Row[]>(`/api/${page}`)
        .then(data => { if (active) { setRows(data); setError('') } })
        .catch((e: Error) => { if (active) setError(e.message) })
    load()
    // ripiego: anche se SSE cade, il polling ricarica tutto
    const timer = setInterval(load, 2500)
    const source = page === 'events' ? new EventSource('/api/stream') : null
    if (source) {
      source.onmessage = m => {
        const row = JSON.parse(m.data) as Row
        setRows(old => [row, ...old.filter(r => r.eventId !== row.eventId)].slice(0, 200))
      }
    }
    return () => { active = false; clearInterval(timer); source?.close() }
  }, [page])

  const replay = (name: string) =>
    getJson<Frame[]>(`/api/recordings/${encodeURIComponent(name)}`)
      .then(setFrames)
      .catch((e: Error) => setError(e.message))

  const columns = rows.length ? Object.keys(rows[0]).filter(c => c !== 'seq' && c !== 'recording') : []

  return (
    <main>
      <h1>Decoy</h1>
      <nav>
        {(Object.keys(PAGES) as Page[]).map(p => (
          <button key={p} disabled={p === page} onClick={() => { setPage(p); setFrames(null) }}>{PAGES[p]}</button>
        ))}
      </nav>
      {error && <p role="alert">Errore: {error}</p>}
      {frames && (
        <section>
          <button onClick={() => setFrames(null)}>Chiudi replay</button>
          <Replay frames={frames} />
        </section>
      )}
      {!rows.length && <p>Nessun dato.</p>}
      <table>
        <thead><tr>{columns.map(c => <th key={c}>{c}</th>)}</tr></thead>
        <tbody>
          {rows.map((row, i) => (
            <tr key={String(row.eventId ?? i)}>
              {columns.map(c => <td key={c}>{String(row[c] ?? '')}</td>)}
              {typeof row.recording === 'string' && (
                <td><button onClick={() => replay(row.recording as string)}>Replay</button></td>
              )}
            </tr>
          ))}
        </tbody>
      </table>
    </main>
  )
}

createRoot(document.getElementById('root')!).render(<App />)

import '@fontsource-variable/source-serif-4/opsz.css'
import './style.css'
import { useEffect, useRef, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { Alarms } from './Alarms'
import { getJson, usePolling } from './api'
import { linkState, type Alarm, type Trap } from './domain'
import { Logo } from './Icons'
import { Events, Tokens, Traps } from './Pages'
import { Replay, type Frame } from './Replay'

const PAGES = { alarms: 'Allarmi', events: 'Eventi', traps: 'Esche', tokens: 'Honeytoken' } as const
type Page = keyof typeof PAGES

function App() {
  const [page, setPage] = useState<Page>('alarms')
  const [frames, setFrames] = useState<Frame[] | null>(null)
  const [replayError, setReplayError] = useState('')
  const alarms = usePolling<Alarm[]>('/api/alarms', 'alarms')
  const traps = usePolling<Trap[]>('/api/traps')
  const count = alarms.data?.length ?? 0
  const link = linkState(alarms.error, alarms.data !== null, traps.data)

  useEffect(() => { document.title = count ? `(${count}) Decoy` : 'Decoy' }, [count])

  const replay = (name: string) => {
    setReplayError('')
    getJson<Frame[]>(`/api/recordings/${encodeURIComponent(name)}`)
      .then(setFrames)
      .catch(() => setReplayError('Registrazione non disponibile: potrebbe essere scaduta o già cancellata.'))
  }

  return (
    <>
      <header className="top">
        <h1><Logo />Decoy</h1>
        <nav aria-label="Pagine">
          {(Object.keys(PAGES) as Page[]).map(p => (
            <button key={p} aria-current={p === page ? 'page' : undefined} onClick={() => setPage(p)}>
              {PAGES[p]}{p === 'alarms' && count > 0 && <span className="count">{count}</span>}
            </button>
          ))}
        </nav>
        <p className={link.down ? 'link link-down' : 'link'}>{link.text}</p>
      </header>
      <main>
        {replayError && <p role="alert" className="page error">{replayError}</p>}
        {page === 'alarms' && (
          <>
            {alarms.error && <p role="alert" className="page error">{alarms.error}</p>}
            {alarms.data ? <Alarms alarms={alarms.data} onReplay={replay} />
              : !alarms.error && <p className="page loading">Carico gli allarmi…</p>}
          </>
        )}
        {page !== 'alarms' && (
          <div className="page block">
            {page === 'events' && <Events onReplay={replay} />}
            {page === 'traps' && <Traps />}
            {page === 'tokens' && <Tokens />}
          </div>
        )}
      </main>
      {frames && <ReplayDialog frames={frames} onClose={() => setFrames(null)} />}
    </>
  )
}

function ReplayDialog({ frames, onClose }: { frames: Frame[]; onClose: () => void }) {
  const ref = useRef<HTMLDialogElement>(null)
  useEffect(() => { if (!ref.current?.open) ref.current?.showModal() }, [])
  return (
    <dialog ref={ref} onClose={onClose} aria-labelledby="replay-title">
      <header>
        <h2 id="replay-title">Sessione SSH registrata</h2>
        <button onClick={() => ref.current?.close()}>Chiudi</button>
      </header>
      {frames.length ? <Replay frames={frames} /> : <p>La sessione non contiene testo.</p>}
    </dialog>
  )
}

createRoot(document.getElementById('root')!).render(<App />)

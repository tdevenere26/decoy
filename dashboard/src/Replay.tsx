export type Frame = { time: number; type: 'c' | 'i' | 'o'; text: string }

const DIRECTION = { c: 'CMD', i: 'IN', o: 'OUT' } as const

// Un elemento per ogni pezzo della sessione: tempo e direzione (CMD = comando inviato insieme alla
// connessione, IN = digitato dall'attaccante, OUT = risposta dell'esca) stanno in colonne proprie, fuori dal testo. Così un output che
// contiene "[1.00s IN ]" resta testo dentro una riga OUT e non sembra un comando digitato.
// React mostra il testo come testo: nessun HTML viene interpretato (RS2); le sequenze del
// terminale le toglie già l'API (TerminalSanitizer).
export function Replay({ frames }: { frames: Frame[] }) {
  return (
    <div className="replay" role="log" aria-label="Replay della sessione SSH">
      {frames.map((f, i) => (
        <div key={i} className={`frame frame-${f.type}`} data-type={f.type}>
          <span className="frame-time">{f.time.toFixed(2)}s</span>{' '}
          <span className="frame-dir">{DIRECTION[f.type]}</span>{' '}
          <pre className="frame-text">{f.text}</pre>
        </div>
      ))}
    </div>
  )
}

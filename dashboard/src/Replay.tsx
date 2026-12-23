export type Frame = { time: number; type: 'i' | 'o'; text: string }

// React mostra il testo come testo: nessun HTML viene interpretato
export function Replay({ frames }: { frames: Frame[] }) {
  return (
    <pre>{frames.map(f => `[${f.time.toFixed(2)}s ${f.type === 'i' ? 'IN ' : 'OUT'}] ${f.text}\n`).join('')}</pre>
  )
}

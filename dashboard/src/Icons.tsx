import { trapType } from './domain'

/** Disegni su una griglia di 24, a tratto, nel colore del testo. */
const SHAPES: Record<string, string> = {
  web: 'M3 5h18v14H3z M3 9.5h18 M6 7.25h.01 M8.5 7.25h.01',
  git: 'M7 8.5v7 M7 13c0-2.5 10 0 10-4.5 M9.5 6a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0z M9.5 18a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0z M19.5 6a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0z',
  ssh: 'M3 5h18v14H3z M7 9.5l3 2.5-3 2.5 M12.5 15H17',
  db: 'M19 6c0 1.66-3.13 3-7 3S5 7.66 5 6s3.13-3 7-3 7 1.34 7 3z M5 6v12c0 1.66 3.13 3 7 3s7-1.34 7-3V6 M5 12c0 1.66 3.13 3 7 3s7-1.34 7-3',
}
const OTHER = 'M12 3l7.8 4.5v9L12 21l-7.8-4.5v-9z' // un'esca di tipo nuovo (RF2)

export function TrapIcon({ trapId }: { trapId: string }) {
  return (
    <svg className="icon" viewBox="0 0 24 24" width="22" height="22" aria-hidden="true">
      <path d={SHAPES[trapType(trapId)] ?? OTHER} />
    </svg>
  )
}

/** Il marchio: una cella di alveare con un'entrata sola, e chi è entrato. */
export function Logo() {
  return (
    <svg className="logo" viewBox="0 0 48 48" width="34" height="34" aria-hidden="true">
      <path
        fill="#f2a900"
        d="M24.00 16.90L30.15 20.45L30.15 27.55L24.00 31.10L17.85 27.55L17.85 20.45zM38.03 16.90L44.18 20.45L44.18 27.55L38.03 31.10L31.88 27.55L31.88 20.45zM31.01 29.05L37.16 32.60L37.16 39.70L31.01 43.25L24.87 39.70L24.87 32.60zM16.99 29.05L23.13 32.60L23.13 39.70L16.99 43.25L10.84 39.70L10.84 32.60zM9.97 16.90L16.12 20.45L16.12 27.55L9.97 31.10L3.82 27.55L3.82 20.45zM16.99 4.75L23.13 8.30L23.13 15.40L16.99 18.95L10.84 15.40L10.84 8.30z"
      />
      <path fill="#d81b60" d="M31.01 4.75L37.16 8.30L37.16 15.40L31.01 18.95L24.87 15.40L24.87 8.30z" />
    </svg>
  )
}

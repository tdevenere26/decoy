// Dati dell'API e loro traduzione in parole. Solo funzioni pure, provate in domain.test.ts:
// nessun testo degli eventi viene interpretato, qui si compongono stringhe che React mostra come testo.

export type DecoyEvent = {
  seq: number
  eventId: string
  timestamp: string
  trapId: string
  eventType: string
  sourceIp: string
  sessionId: string | null
  honeytokenId: string | null
  mitreTechnique: string | null
  recording: string | null
  details: string
}

export type Alarm = {
  alarmId: string
  createdAt: string
  attackerIp: string | null
  path: string | null
  techniques: string | null
}

export type PathNode = {
  event_id: string
  timestamp: string
  trap_id: string
  event_type: string
  source_ip: string
  honeytoken_id: string | null
}

export type Trap = { trapId: string; trapType: string; status: string; lastSeen: string | null }
export type Stat = { trapId: string; trapType: string; interactions: number; topTechniques: string }
export type Token = { tokenId: string; type: string; placedIn: string; revoked: boolean }

const TRAP_NAMES: Record<string, string> = {
  web: 'Pannello web', git: 'Server Git', ssh: 'Server SSH', db: 'Database',
}
const TRAP_ORDER = ['web', 'git', 'ssh', 'db']

/** Il tipo sta nel nome della trappola: "ssh-01" -> "ssh". */
export const trapType = (trapId: string) => trapId.replace(/-\d+$/, '')

/** Una trappola di tipo nuovo (RF2) si mostra con il suo id. */
export const trapName = (trapId: string) => TRAP_NAMES[trapType(trapId)] ?? trapId

const rank = (trapId: string) => {
  const i = TRAP_ORDER.indexOf(trapType(trapId))
  return i < 0 ? TRAP_ORDER.length : i
}

/** Le corsie del disegno: sempre le quattro esche, nello stesso ordine, più quelle nuove. */
export function lanes(path: PathNode[]): string[] {
  const seen = [...new Set(path.map(n => n.trap_id))]
  const missing = TRAP_ORDER.filter(t => !seen.some(id => trapType(id) === t)).map(t => `${t}-01`)
  return [...seen, ...missing].sort((a, b) => rank(a) - rank(b) || a.localeCompare(b))
}

const TECHNIQUES: Record<string, string> = {
  T1078: 'Accesso con credenziali valide',
  T1083: 'Esplorazione di file e cartelle',
  T1110: 'Tentativi di indovinare la password',
  T1190: 'Attacco a un\'applicazione esposta',
  'T1213.003': 'Dati presi da un repository di codice',
  'T1552.001': 'Credenziali trovate nei file',
}
export const techniqueName = (id: string) => TECHNIQUES[id] ?? ''

const EVENT_NAMES: Record<string, string> = {
  auth_denied: 'Accesso negato',
  db_connection: 'Collegamento al database',
  git_access: 'Repository scaricato',
  honeytoken_read: 'Honeytoken letto',
  honeytoken_used: 'Honeytoken usato',
  login_attempt: 'Accesso fallito',
  login_success: 'Accesso riuscito',
  page_view: 'Pagina visitata',
  path_traversal: 'Lettura di un file fuori dalla cartella',
  recon_404: 'Pagina inesistente cercata',
  sql_injection: 'SQL injection',
  ssh_command: 'Attività nella sessione',
  ssh_session_state: 'Sessione SSH',
}
export const eventName = (type: string) => EVENT_NAMES[type] ?? type

/** I campi JSON arrivano dall'API come testo; un valore non leggibile non deve fermare la pagina. */
export function parse<T>(text: string | null | undefined, fallback: T): T {
  if (!text) return fallback
  try {
    return (JSON.parse(text) as T) ?? fallback
  } catch {
    return fallback
  }
}

/** Titolo e contenuto di un evento. "code" è il testo scritto o ricevuto dall'attaccante. */
export function describe(e: DecoyEvent): { title: string; code?: string } {
  const d = parse<Record<string, unknown>>(e.details, {})
  const s = (key: string) => (d[key] === undefined || d[key] === null || d[key] === '' ? undefined : String(d[key]))
  const as = s('username') ? ` come ${s('username')}` : ''
  const name = eventName(e.eventType)
  switch (e.eventType) {
    case 'login_success':
    case 'login_attempt':
      return { title: name + (as || (s('role') ? ` come ${s('role')}` : '')) }
    case 'honeytoken_used': {
      const who = s('role') ?? s('username')
      return { title: `${name}: ${e.honeytokenId ?? 'sconosciuto'}${who ? `, accesso come ${who}` : ''}` }
    }
    case 'sql_injection':
      return d.password_injection === true
        ? { title: `${name} nella password` }
        : { title: `${name} ${s('q') ? 'nella ricerca' : 'nel login'}`, code: s('q') ?? s('username') }
    case 'path_traversal':
      return { title: name + (d.blocked === true ? ' (bloccata)' : ''), code: s('nome') }
    case 'ssh_session_state':
      return s('state') === 'chiusa'
        ? { title: 'Sessione SSH chiusa' }
        : { title: s('command') ? 'Comando eseguito' : 'Sessione SSH aperta', code: s('command') }
    case 'ssh_command':
      return { title: s('source_type') === 'ssh.output' ? 'Risposta dell\'esca' : 'Digitato dall\'attaccante', code: s('text') }
    case 'git_access':
      return { title: s('action') === 'push' ? 'Tentativo di modificare il repository' : name, code: s('repository') }
    case 'db_connection':
      return { title: name + (s('role') ? ` come ${s('role')}` : '') }
    default:
      return { title: name, code: s('path') ?? s('nome') ?? s('q') }
  }
}

export type Stop = PathNode & { count: number }

/**
 * Le tappe del percorso: senza le aperture e chiusure di sessione, che non sono azioni, e con le
 * azioni uguali di seguito riunite in una sola (cento password provate sono una tappa, non cento).
 */
export function stops(path: PathNode[]): Stop[] {
  const actions = path.filter(n => n.event_type !== 'ssh_session_state')
  const result: Stop[] = []
  for (const n of actions.length ? actions : path) {
    const last = result[result.length - 1]
    if (last && last.trap_id === n.trap_id && last.event_type === n.event_type
        && last.honeytoken_id === n.honeytoken_id && last.source_ip === n.source_ip) {
      last.count++
    } else {
      result.push({ ...n, count: 1 })
    }
  }
  return result
}

export function duration(from: string, to: string): string {
  const s = Math.max(0, (Date.parse(to) - Date.parse(from)) / 1000)
  if (s < 60) return s < 1.5 ? '1 secondo' : `${Math.round(s)} secondi`
  const m = Math.round(s / 60)
  return m === 1 ? '1 minuto' : `${m} minuti`
}

const list = (items: string[]) =>
  items.length < 2 ? items.join('') : `${items.slice(0, -1).join(', ')} e ${items[items.length - 1]}`

export type Story = { summary: string; pivot: string }

/** Che cosa è successo, in una o due frasi. */
export function story(attackerIp: string | null, path: PathNode[]): Story {
  if (!path.length) return { summary: 'Percorso non disponibile.', pivot: '' }
  const visited = [...new Set(path.map(n => n.trap_id))]
  const tokens = [...new Set(path.flatMap(n => n.event_type === 'honeytoken_used' && n.honeytoken_id ? [n.honeytoken_id] : []))]
  const time = duration(path[0].timestamp, path[path.length - 1].timestamp)
  const where = visited.length === 1
    ? `Ha colpito una sola esca, ${trapName(visited[0])}, per ${time}`
    : `Ha attraversato ${visited.length} esche in ${time}: ${list(visited.map(trapName))}`
  const what = tokens.length
    ? `. Ha usato ${tokens.length === 1 ? 'l\'honeytoken' : 'gli honeytoken'} ${list(tokens)}.` : '.'
  const through = path.find(n => attackerIp !== null && n.source_ip !== attackerIp)
  return {
    summary: where + what,
    pivot: through
      ? `Sull'esca ${trapName(through.trap_id)} è arrivato da ${through.source_ip}, non dal suo indirizzo: `
        + 'è passato attraverso un\'altra esca.'
      : '',
  }
}

const TIME = new Intl.DateTimeFormat('it-IT', { hour: '2-digit', minute: '2-digit', second: '2-digit' })
const DAY = new Intl.DateTimeFormat('it-IT', { day: 'numeric', month: 'long' })
const valid = (iso: string | null): iso is string => !!iso && !Number.isNaN(Date.parse(iso))

/** Ora locale del computer: l'API manda gli orari in UTC. */
export const time = (iso: string | null) => (valid(iso) ? TIME.format(new Date(iso)) : '-')
export const day = (iso: string | null) => (valid(iso) ? DAY.format(new Date(iso)) : '-')

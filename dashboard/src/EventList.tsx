import { TrapIcon } from './Icons'
import { describe, parse, techniqueName, time, trapName, type DecoyEvent } from './domain'

/** Elenco di eventi, usato nella pagina Eventi e dentro ogni allarme. */
export function EventList({ events, onReplay }: { events: DecoyEvent[]; onReplay: (recording: string) => void }) {
  return (
    <div className="scroll">
      <table className="events">
        <thead>
          <tr><th>Ora</th><th>Esca</th><th>Che cosa è successo</th><th>Da</th><th>Tecnica</th></tr>
        </thead>
        <tbody>
          {events.map(e => {
            const { title, code } = describe(e)
            return (
              <tr key={e.eventId} className={e.eventType === 'honeytoken_used' ? 'with-token' : undefined}>
                <td className="when">{time(e.timestamp)}</td>
                <td><span className="trap"><TrapIcon trapId={e.trapId} />{trapName(e.trapId)}</span></td>
                <td className="what">
                  <span className="title">{title}</span>
                  {code && <pre>{code}</pre>}
                  <span className="actions">
                    {e.recording && e.eventType === 'ssh_session_state'
                      && <button onClick={() => onReplay(e.recording as string)}>Rivedi la sessione</button>}
                    <details>
                      <summary>Dati completi</summary>
                      <pre>{JSON.stringify(parse<unknown>(e.details, e.details), null, 2)}</pre>
                    </details>
                  </span>
                </td>
                <td className="when">{e.sourceIp}</td>
                <td>{e.mitreTechnique && <span title={techniqueName(e.mitreTechnique)}>{e.mitreTechnique}</span>}</td>
              </tr>
            )
          })}
        </tbody>
      </table>
    </div>
  )
}

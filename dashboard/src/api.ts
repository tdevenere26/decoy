import { useEffect, useState } from 'react'

export async function getJson<T>(url: string): Promise<T> {
  // senza un limite, con l'API spenta la richiesta resta appesa e la pagina sembra collegata
  const r = await fetch(url, { signal: AbortSignal.timeout(4000) })
  if (r.status === 401) throw new Error('Accesso non riuscito. Ricarica la pagina e inserisci utente e password.')
  if (!r.ok) throw new Error(`L'API non è disponibile (HTTP ${r.status}). Controlla che il servizio api sia acceso.`)
  return r.json() as Promise<T>
}

/**
 * Rilegge l'indirizzo ogni 2,5 secondi. data è null finché non arriva la prima risposta.
 * Con pushed i dati arrivano anche in push, appena cambiano (SSE, RF30): la rilettura resta come
 * ripiego se il canale cade.
 */
export function usePolling<T>(url: string, pushed?: string): { data: T | null; error: string } {
  const [state, setState] = useState<{ url: string; data: T | null; error: string }>({ url, data: null, error: '' })
  useEffect(() => {
    let active = true
    const load = () => getJson<T>(url)
      .then(data => { if (active) setState({ url, data, error: '' }) })
      .catch((e: Error) => {
        // TypeError: il server non c'è; TimeoutError: c'è, ma non risponde in tempo
        const error = e instanceof TypeError || e.name === 'TimeoutError'
          ? 'Nessuna risposta dal laboratorio. Controlla che i servizi dashboard e api siano accesi.' : e.message
        if (active) setState(old => ({ url, data: old.url === url ? old.data : null, error }))
      })
    void load()
    const timer = setInterval(load, 2500)
    const source = pushed ? new EventSource('/api/stream') : null
    source?.addEventListener(pushed!, m => {
      if (active) setState({ url, data: JSON.parse(m.data as string) as T, error: '' })
    })
    return () => { active = false; clearInterval(timer); source?.close() }
  }, [url, pushed])
  return state.url === url ? state : { data: null, error: '' }
}

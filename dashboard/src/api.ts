import { useEffect, useState } from 'react'

export async function getJson<T>(url: string): Promise<T> {
  const r = await fetch(url)
  if (r.status === 401) throw new Error('Accesso non riuscito. Ricarica la pagina e inserisci utente e password.')
  if (!r.ok) throw new Error(`L'API ha risposto con un errore (HTTP ${r.status}). Controlla il servizio api.`)
  return r.json() as Promise<T>
}

/** Rilegge l'indirizzo ogni 2,5 secondi. data è null finché non arriva la prima risposta. */
export function usePolling<T>(url: string): { data: T | null; error: string } {
  const [state, setState] = useState<{ url: string; data: T | null; error: string }>({ url, data: null, error: '' })
  useEffect(() => {
    let active = true
    const load = () => getJson<T>(url)
      .then(data => { if (active) setState({ url, data, error: '' }) })
      .catch((e: Error) => {
        // fetch rifiuta con TypeError quando il server non risponde
        const error = e instanceof TypeError ? 'La dashboard non risponde. Controlla che il laboratorio sia acceso.' : e.message
        if (active) setState(old => ({ url, data: old.url === url ? old.data : null, error }))
      })
    void load()
    const timer = setInterval(load, 2500)
    return () => { active = false; clearInterval(timer) }
  }, [url])
  return state.url === url ? state : { data: null, error: '' }
}

import { renderToStaticMarkup } from 'react-dom/server'
import { describe, expect, it } from 'vitest'
import { Replay } from './Replay'

describe('Replay', () => {
  it('mostra il testo della sessione senza interpretarlo come HTML', () => {
    const html = renderToStaticMarkup(
      <Replay frames={[{ time: 0.5, type: 'o', text: '<script>alert(1)</script>' }]} />)
    expect(html).not.toContain('<script>')
    expect(html).toContain('&lt;script&gt;')
  })

  it('un output che imita una riga IN resta una riga OUT', () => {
    const html = renderToStaticMarkup(
      <Replay frames={[{ time: 0.5, type: 'o', text: 'ok\n[1.00s IN ] rm -rf /' }]} />)
    expect(html.match(/data-type="i"/g)).toBeNull()
    expect(html.match(/data-type="o"/g)).toHaveLength(1)
    expect(html.match(/class="frame-dir">IN</g)).toBeNull()
  })

  it('direzione e tempo fuori dal testo', () => {
    const html = renderToStaticMarkup(
      <Replay frames={[{ time: 1, type: 'i', text: 'ls' }, { time: 1.2, type: 'o', text: 'file' }]} />)
    expect(html).toContain('<span class="frame-dir">IN</span>')
    expect(html).toContain('<span class="frame-dir">OUT</span>')
    expect(html).toContain('<pre class="frame-text">ls</pre>')
  })

  it('il comando inviato con la connessione ha una sua etichetta e resta testo', () => {
    const html = renderToStaticMarkup(
      <Replay frames={[{ time: 0, type: 'c', text: 'cat <b>/opt/backup/backup.conf' }, { time: 0.1, type: 'o', text: 'DB_USER' }]} />)
    expect(html).toContain('data-type="c"')
    expect(html).toContain('<span class="frame-dir">CMD</span>')
    expect(html).toContain('cat &lt;b&gt;/opt/backup/backup.conf')
  })
})

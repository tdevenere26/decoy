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
})

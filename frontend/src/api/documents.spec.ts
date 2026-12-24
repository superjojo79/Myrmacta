import { afterEach, describe, expect, it, vi } from 'vitest'
import axios from 'axios'
import { previewHtml, previewPdf } from './documents'
import { toProblemDetail } from './http'

const body = JSON.stringify({ status: 400, detail: 'Unknown template variable: x' })

describe('aperçu de document : la raison du refus', () => {
  afterEach(() => vi.restoreAllMocks())

  it.each([
    ['HTML', () => previewHtml({ htmlContent: 'x' }), body],
    ['PDF', () => previewPdf({ htmlContent: 'x' }), new Blob([body])],
  ])('reads the detail of a refused %s preview', async (_kind, call, data) => {
    vi.spyOn(axios, 'post').mockRejectedValue({ response: { status: 400, data }, message: 'Request failed with status code 400' })
    const error = await call().catch((e) => e)
    expect(toProblemDetail(error).detail).toBe('Unknown template variable: x')
  })

  it('leaves a body that is not a problem as it is', async () => {
    vi.spyOn(axios, 'post').mockRejectedValue({ response: { status: 502, data: '<html>' }, message: 'bad gateway' })
    const error = await previewHtml({ htmlContent: 'x' }).catch((e) => e)
    expect(toProblemDetail(error).detail).toBe('bad gateway')
  })
})

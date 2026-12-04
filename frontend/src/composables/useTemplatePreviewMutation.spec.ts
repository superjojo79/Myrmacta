import { defineComponent, shallowRef } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { previewHtml, previewPdf } from '@/api/documents'
import { i18n } from '@/i18n'
import { useTemplatePreview } from './useTemplatePreview'

vi.mock('@/api/documents', () => ({ previewHtml: vi.fn(), previewPdf: vi.fn() }))

const problem = (detail?: string) => ({ response: { data: detail ? { detail } : { title: 't' }, status: 400 } })

function mountPreview(html = shallowRef('<p>x</p>'), enabled?: ReturnType<typeof shallowRef<boolean>>) {
  let api!: ReturnType<typeof useTemplatePreview>
  const wrapper = mount(
    defineComponent({
      setup() {
        api = useTemplatePreview({ htmlContent: html, variables: shallowRef({}), enabled })
        return {}
      },
      template: '<div />',
    }),
  )
  return { api, wrapper, html }
}

beforeEach(() => {
  vi.useFakeTimers()
  vi.mocked(previewHtml).mockReset().mockResolvedValue('<p>ok</p>')
  vi.mocked(previewPdf).mockReset().mockResolvedValue(new Blob(['%PDF']))
  vi.stubGlobal('URL', { createObjectURL: vi.fn(() => 'blob:1'), revokeObjectURL: vi.fn() })
})
afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('useTemplatePreview : état et aperçu HTML', () => {
  it('démarre vide', () => {
    const { api } = mountPreview()
    expect(api.html.value).toBe('')
    expect(api.pdfUrl.value).toBeNull()
    expect(api.loading.value).toBe(false)
    expect(api.error.value).toBeNull()
  })

  it('attend 400 ms, passe loading pendant l’appel, puis le coupe', async () => {
    const { api } = mountPreview()
    await vi.advanceTimersByTimeAsync(399)
    expect(previewHtml).not.toHaveBeenCalled()
    let seen = false
    vi.mocked(previewHtml).mockImplementationOnce(async () => {
      seen = api.loading.value
      return '<b>1</b>'
    })
    await vi.advanceTimersByTimeAsync(1)
    expect(seen).toBe(true)
    expect(api.html.value).toBe('<b>1</b>')
    expect(api.loading.value).toBe(false)
  })

  it('un contenu vide vide l’aperçu sans appel, et efface l’erreur', async () => {
    const html = shallowRef('<p>x</p>')
    const { api } = mountPreview(html)
    await vi.advanceTimersByTimeAsync(400)
    expect(api.html.value).toBe('<p>ok</p>')
    vi.mocked(previewHtml).mockClear()
    api.error.value = 'ancienne'
    html.value = '   \n '
    await vi.advanceTimersByTimeAsync(400)
    expect(previewHtml).not.toHaveBeenCalled()
    expect(api.html.value).toBe('')
    expect(api.error.value).toBeNull()
  })

  it('désactivé : annule l’appel en cours et ne programme rien', async () => {
    const enabled = shallowRef(true)
    const { api } = mountPreview(shallowRef('<p>x</p>'), enabled)
    let signal!: AbortSignal
    vi.mocked(previewHtml).mockImplementationOnce((_body, s) => {
      signal = s as AbortSignal
      return new Promise(() => {})
    })
    await vi.advanceTimersByTimeAsync(400)
    expect(signal.aborted).toBe(false)
    enabled.value = false
    await flushPromises()
    expect(signal.aborted).toBe(true)
    vi.mocked(previewHtml).mockClear()
    await vi.advanceTimersByTimeAsync(2000)
    expect(previewHtml).not.toHaveBeenCalled()
    expect(api.loading.value).toBe(true) // appel annulé : l'état n'est pas touché par l'abandon
  })

  it('un changement avant l’échéance annule le minuteur précédent', async () => {
    const html = shallowRef('<p>1</p>')
    mountPreview(html)
    await vi.advanceTimersByTimeAsync(300)
    html.value = '<p>2</p>'
    await vi.advanceTimersByTimeAsync(300)
    expect(previewHtml).not.toHaveBeenCalled()
    await vi.advanceTimersByTimeAsync(100)
    expect(previewHtml).toHaveBeenCalledTimes(1)
  })

  it('réagit à une modification profonde des variables', async () => {
    const variables = shallowRef<Record<string, unknown>>({ a: { b: 1 } })
    mount(defineComponent({ setup: () => { useTemplatePreview({ htmlContent: shallowRef('x'), variables }); return {} }, template: '<i />' }))
    await vi.advanceTimersByTimeAsync(400)
    expect(previewHtml).toHaveBeenCalledTimes(1)
    ;(variables.value.a as { b: number }).b = 2
    variables.value = { ...variables.value }
    await vi.advanceTimersByTimeAsync(400)
    expect(previewHtml).toHaveBeenCalledTimes(2)
  })

  it('appelle l’aperçu immédiatement armé (immediate)', async () => {
    mountPreview()
    await vi.advanceTimersByTimeAsync(400)
    expect(previewHtml).toHaveBeenCalledWith({ htmlContent: '<p>x</p>', variables: {} }, expect.any(AbortSignal))
  })

  it('remonte l’erreur, sinon le message par défaut, et ignore un abandon', async () => {
    const html = shallowRef('<p>x</p>')
    const { api } = mountPreview(html)
    vi.mocked(previewHtml).mockRejectedValueOnce(problem('KO'))
    await vi.advanceTimersByTimeAsync(400)
    expect(api.error.value).toBe('KO')
    expect(api.loading.value).toBe(false)

    vi.mocked(previewHtml).mockRejectedValueOnce(problem())
    html.value = '<p>y</p>'
    await vi.advanceTimersByTimeAsync(400)
    expect(api.error.value).toBe(i18n.global.t('common.errors.previewHtml'))
    expect(api.error.value).not.toBe('')
  })

  it.each([
    ['DOMException AbortError', () => new DOMException('x', 'AbortError')],
    ['code ERR_CANCELED', () => ({ code: 'ERR_CANCELED' })],
  ])('ignore un abandon (%s)', async (_n, make) => {
    const { api } = mountPreview()
    vi.mocked(previewHtml).mockRejectedValueOnce(make())
    await vi.advanceTimersByTimeAsync(400)
    expect(api.error.value).toBeNull()
  })

  it.each([
    ['DOMException d’un autre nom', () => new DOMException('x', 'NetworkError')],
    ['objet avec un autre code', () => ({ code: 'ECONNRESET' })],
    ['objet sans code', () => ({ message: 'm' })],
    ['chaîne', () => 'boom'],
    ['null', () => null],
  ])('traite comme une erreur : %s', async (_n, make) => {
    const { api } = mountPreview()
    vi.mocked(previewHtml).mockRejectedValueOnce(make())
    await vi.advanceTimersByTimeAsync(400)
    expect(api.error.value).not.toBeNull()
    expect(api.loading.value).toBe(false)
  })

  it('un appel abandonné ne coupe pas loading du suivant', async () => {
    const html = shallowRef('<p>1</p>')
    const { api } = mountPreview(html)
    let rejectFirst: (e: unknown) => void = () => {}
    vi.mocked(previewHtml).mockImplementationOnce(() => new Promise((_, rej) => (rejectFirst = rej)))
    await vi.advanceTimersByTimeAsync(400)
    vi.mocked(previewHtml).mockImplementationOnce(() => new Promise(() => {}))
    html.value = '<p>2</p>'
    await vi.advanceTimersByTimeAsync(400)
    expect(api.loading.value).toBe(true)
    rejectFirst(new DOMException('x', 'AbortError'))
    await flushPromises()
    expect(api.loading.value).toBe(true)
  })
})

describe('useTemplatePreview : PDF et démontage', () => {
  it('génère le PDF, remplace l’URL précédente', async () => {
    const { api } = mountPreview()
    let seen = false
    vi.mocked(previewPdf).mockImplementationOnce(async () => {
      seen = api.loading.value
      return new Blob(['a'])
    })
    await api.previewPdf()
    expect(seen).toBe(true)
    expect(previewPdf).toHaveBeenCalledWith({ htmlContent: '<p>x</p>', variables: {} })
    expect(api.pdfUrl.value).toBe('blob:1')
    expect(URL.revokeObjectURL).not.toHaveBeenCalled()
    expect(api.loading.value).toBe(false)
    vi.mocked(URL.createObjectURL).mockReturnValueOnce('blob:2')
    await api.previewPdf()
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:1')
    expect(api.pdfUrl.value).toBe('blob:2')
  })

  it('ne fait rien si désactivé ou si le contenu est vide', async () => {
    const enabled = shallowRef(false)
    const { api } = mountPreview(shallowRef('<p>x</p>'), enabled)
    await api.previewPdf()
    expect(previewPdf).not.toHaveBeenCalled()
    expect(api.loading.value).toBe(false)
    const empty = mountPreview(shallowRef(' '))
    await empty.api.previewPdf()
    expect(previewPdf).not.toHaveBeenCalled()
    expect(empty.api.loading.value).toBe(false)
  })

  it('remonte l’erreur de génération', async () => {
    const { api } = mountPreview()
    api.error.value = 'ancienne'
    vi.mocked(previewPdf).mockRejectedValueOnce(problem('pdf KO'))
    await api.previewPdf()
    expect(api.error.value).toBe('pdf KO')
    expect(api.loading.value).toBe(false)
    vi.mocked(previewPdf).mockRejectedValueOnce(problem())
    await api.previewPdf()
    expect(api.error.value).toBe(i18n.global.t('common.errors.previewPdf'))
    expect(api.error.value).not.toBe('')
    await api.previewPdf()
    expect(api.error.value).toBeNull()
  })

  it('au démontage : annule le minuteur, l’appel en cours et libère l’URL', async () => {
    const { api, wrapper } = mountPreview()
    await api.previewPdf()
    const clear = vi.spyOn(globalThis, 'clearTimeout')
    let signal!: AbortSignal
    vi.mocked(previewHtml).mockImplementationOnce((_b, s) => {
      signal = s as AbortSignal
      return new Promise(() => {})
    })
    await vi.advanceTimersByTimeAsync(400)
    clear.mockClear()
    wrapper.unmount()
    expect(signal.aborted).toBe(true)
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:1')
    // minuteur encore armé : démontage avant échéance
    vi.mocked(previewHtml).mockClear()
    const second = mountPreview(shallowRef('<p>z</p>'))
    second.wrapper.unmount()
    await vi.advanceTimersByTimeAsync(1000)
    expect(previewHtml).not.toHaveBeenCalled()
    expect(clear).toHaveBeenCalled()
  })

  it('au démontage sans PDF : ne libère rien', async () => {
    const { wrapper } = mountPreview()
    await vi.advanceTimersByTimeAsync(400)
    wrapper.unmount()
    expect(URL.revokeObjectURL).not.toHaveBeenCalled()
  })
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  apiBase,
  completeCardSignature,
  declineSignature,
  fetchSignatureContext,
  fetchSignatureDocument,
  fetchTask,
  navigateTo,
  prepareCardSignature,
  signDocument,
  startIdentity,
  submitAnswers,
  uploadAttachment,
  uploadSignedDocument,
} from './api'

const TOKEN = 'tok'

function stub(status = 200, body: unknown = { ok: 1 }, blob: unknown = 'BLOB') {
  const fetchMock = vi.fn().mockResolvedValue({
    ok: status >= 200 && status < 300,
    status,
    json: () => Promise.resolve(body),
    blob: () => Promise.resolve(blob),
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

const call = (m: ReturnType<typeof stub>, i = 0) => {
  const [url, init] = m.mock.calls[i] as [string, RequestInit & { headers: Headers }]
  return { url, init, headers: init.headers }
}

beforeEach(() => {
  vi.stubGlobal('location', { pathname: '/t1/portal/x', assign: vi.fn() })
})
afterEach(() => {
  vi.unstubAllGlobals()
})

describe('apiBase', () => {
  it('un chemin qui commence par /portal/ n’a pas de préfixe', () => {
    expect(apiBase('/portal/')).toBe('/api/portal/task')
    expect(apiBase('/a/portal/b/portal/c')).toBe('/a/portal/b/api/portal/task')
    expect(apiBase('/nope')).toBe('/api/portal/task')
  })
})

describe('requêtes de tâche', () => {
  it('fetchTask : GET sur la base, jeton et Accept en en-têtes, sans cookies', async () => {
    const m = stub(200, { id: 't' })
    expect(await fetchTask(TOKEN)).toEqual({ id: 't' })
    const { url, init, headers } = call(m)
    expect(url).toBe('/t1/api/portal/task')
    expect(headers.get('X-Portal-Token')).toBe(TOKEN)
    expect(headers.get('Accept')).toBe('application/json')
    expect(init.credentials).toBe('omit')
    expect(init.method).toBeUndefined()
  })

  it('une preuve d’identité remplace le jeton', async () => {
    const m = stub()
    await fetchTask({ proof: 'P' } as never)
    const { headers } = call(m)
    expect(headers.get('X-Portal-Identity')).toBe('P')
    expect(headers.get('X-Portal-Token')).toBeNull()
  })

  it('204 : rien à lire', async () => {
    stub(204, null)
    expect(await fetchTask(TOKEN)).toBeUndefined()
  })

  it('uploadAttachment : multipart avec le libellé rogné et la clé de pièce seulement s’ils existent', async () => {
    const m = stub(200, { id: 'a' })
    const file = new File(['x'], 'f.txt')
    await uploadAttachment(TOKEN, file, '  Ma pièce  ', 'KEY')
    const first = call(m)
    expect(first.url).toBe('/t1/api/portal/task/attachments')
    let init = first.init
    expect(init.method).toBe('POST')
    expect(Object.fromEntries((init.body as FormData).entries())).toEqual({ file: expect.any(File), label: 'Ma pièce', pieceKey: 'KEY' })
    await uploadAttachment(TOKEN, file, '   ')
    ;({ init } = call(m, 1))
    expect(Object.fromEntries((init.body as FormData).entries())).toEqual({ file: expect.any(File) })
    await uploadAttachment(TOKEN, file, 'L', '')
    ;({ init } = call(m, 2))
    expect(Object.fromEntries((init.body as FormData).entries())).toEqual({ file: expect.any(File), label: 'L' })
  })

  it('submitAnswers : POST JSON', async () => {
    const m = stub(204, null)
    await submitAnswers(TOKEN, { a: 1 })
    const { url, init, headers } = call(m)
    expect(url).toBe('/t1/api/portal/task/submit')
    expect(init.method).toBe('POST')
    expect(headers.get('Content-Type')).toBe('application/json')
    expect(init.body).toBe(JSON.stringify({ answers: { a: 1 } }))
  })

  it('startIdentity : POST sur la base d’identité et renvoie l’URL d’autorisation', async () => {
    const m = stub(200, { authorizationUrl: 'https://idp/auth' })
    expect(await startIdentity(TOKEN, 'ITSME')).toBe('https://idp/auth')
    const { url, init, headers } = call(m)
    expect(url).toBe('/t1/api/portal/identity/start')
    expect(init.method).toBe('POST')
    expect(headers.get('Content-Type')).toBe('application/json')
    expect(init.body).toBe(JSON.stringify({ provider: 'ITSME' }))
  })

  it('navigateTo : navigation de premier niveau', () => {
    navigateTo('https://idp/auth')
    expect(window.location.assign).toHaveBeenCalledWith('https://idp/auth')
  })
})

describe('erreurs', () => {
  it('lit détail et code du corps', async () => {
    stub(422, { detail: 'refus', code: 'BAD' })
    await expect(fetchTask(TOKEN)).rejects.toMatchObject({ status: 422, detail: 'refus', code: 'BAD' })
  })

  it('ignore des champs qui ne sont pas des chaînes', async () => {
    stub(400, { detail: 3, code: 4 })
    const err = await fetchTask(TOKEN).catch((e) => e)
    expect(err.detail).toBe('')
    expect(err.code).toBeUndefined()
  })

  it('un corps illisible donne une erreur sans détail', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({ ok: false, status: 500, json: () => Promise.reject(new Error('x')) }))
    const err = await fetchTask(TOKEN).catch((e) => e)
    expect(err).toMatchObject({ status: 500, detail: '' })
    expect(err.code).toBeUndefined()
  })
})

describe('signature', () => {
  it('contexte : GET JSON sur /signature', async () => {
    const m = stub(200, { signerName: 'S' })
    expect(await fetchSignatureContext(TOKEN)).toEqual({ signerName: 'S' })
    const { url, init, headers } = call(m)
    expect(url).toBe('/t1/api/portal/signature')
    expect(headers.get('X-Portal-Token')).toBe(TOKEN)
    expect(headers.get('Accept')).toBe('application/json')
    expect(init.credentials).toBe('omit')
  })

  it('document : GET lu en blob', async () => {
    const m = stub(200, { no: 1 }, 'PDF')
    expect(await fetchSignatureDocument(TOKEN)).toBe('PDF')
    expect(call(m).url).toBe('/t1/api/portal/signature/document')
  })

  it('une erreur de signature porte son code', async () => {
    stub(409, { detail: 'd', code: 'C' })
    await expect(signDocument(TOKEN)).rejects.toMatchObject({ status: 409, code: 'C' })
    await expect(fetchSignatureDocument(TOKEN)).rejects.toMatchObject({ status: 409 })
  })

  it('sign : POST JSON', async () => {
    const m = stub(200, { status: 'SIGNED' })
    expect(await signDocument(TOKEN)).toEqual({ status: 'SIGNED' })
    const { url, init, headers } = call(m)
    expect(url).toBe('/t1/api/portal/signature/sign')
    expect(init.method).toBe('POST')
    expect(headers.get('Accept')).toBe('application/json')
    expect(headers.get('X-Portal-Token')).toBe(TOKEN)
  })

  it('decline : motif rogné, ou null s’il est vide', async () => {
    const m = stub(200, { status: 'DECLINED' })
    await declineSignature(TOKEN, '  trop cher ')
    const decline = call(m)
    let init = decline.init
    const { url, headers } = decline
    expect(url).toBe('/t1/api/portal/signature/decline')
    expect(init.method).toBe('POST')
    expect(headers.get('Content-Type')).toBe('application/json')
    expect(headers.get('Accept')).toBe('application/json')
    expect(init.body).toBe(JSON.stringify({ reason: 'trop cher' }))
    await declineSignature(TOKEN, '   ')
    ;({ init } = call(m, 1))
    expect(init.body).toBe(JSON.stringify({ reason: null }))
  })

  it('PDF signé : multipart POST', async () => {
    const m = stub(200, { status: 'SIGNED' })
    await uploadSignedDocument(TOKEN, new File(['x'], 's.pdf'))
    const { url, init, headers } = call(m)
    expect(url).toBe('/t1/api/portal/signature/signed-document')
    expect(init.method).toBe('POST')
    expect(headers.get('Accept')).toBe('application/json')
    expect(Object.fromEntries((init.body as FormData).entries())).toEqual({ file: expect.any(File) })
  })

  it('carte : prépare et termine en JSON', async () => {
    const m = stub(200, { digest: 'D' })
    await prepareCardSignature(TOKEN, { certificate: 'C' } as never)
    let { url, init, headers } = call(m)
    expect(url).toBe('/t1/api/portal/signature/card-signature/prepare')
    expect(init.method).toBe('POST')
    expect(headers.get('Content-Type')).toBe('application/json')
    expect(headers.get('Accept')).toBe('application/json')
    expect(init.body).toBe(JSON.stringify({ certificate: 'C' }))
    await completeCardSignature(TOKEN, { signature: 'S' } as never)
    ;({ url, init, headers } = call(m, 1))
    expect(url).toBe('/t1/api/portal/signature/card-signature/complete')
    expect(init.method).toBe('POST')
    expect(headers.get('Content-Type')).toBe('application/json')
    expect(headers.get('Accept')).toBe('application/json')
    expect(init.body).toBe(JSON.stringify({ signature: 'S' }))
  })
})

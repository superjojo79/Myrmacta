import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import axios from 'axios'
import {
  apiContextPath,
  configureHttpClient,
  fieldErrorsOf,
  resolveApiBaseUrl,
  schemaDuplicatesOf,
  toProblemDetail,
} from './http'

describe('fieldErrorsOf', () => {
  it('garde le message et la référence quand ils sont des chaînes, sinon des valeurs par défaut', () => {
    expect(
      fieldErrorsOf({
        errors: [
          { field: 'f', code: 'c', message: 'm', reference: 'r' },
          { field: 'g', code: 'd', message: 3, reference: 4 },
          { field: 'h', code: 'e' },
        ],
      }),
    ).toEqual([
      { field: 'f', code: 'c', message: 'm', reference: 'r' },
      { field: 'g', code: 'd', message: '', reference: null },
      { field: 'h', code: 'e', message: '', reference: null },
    ])
  })

  it('ignore ce qui n’est pas un objet utilisable', () => {
    expect(fieldErrorsOf({ errors: [null, 'x', [], { field: 1, code: 'c' }, { field: 'f', code: 2 }, { field: 'f' }] })).toEqual([])
    expect(fieldErrorsOf({ errors: 'x' })).toEqual([])
    expect(fieldErrorsOf({})).toEqual([])
  })
})

describe('schemaDuplicatesOf', () => {
  it('garde les entrées bien formées, avec le compteur seulement s’il est un nombre', () => {
    expect(
      schemaDuplicatesOf({
        duplicates: [
          { field: 'f', value: 'v', references: ['a', 'b'], referenceCount: 5 },
          { field: 'g', value: 'w', references: [], referenceCount: '5' },
          { field: 'h', value: 'x', references: [] },
          { field: 'i', value: 'y', references: [], referenceCount: 0 },
        ],
      }),
    ).toEqual([
      { field: 'f', value: 'v', references: ['a', 'b'], referenceCount: 5 },
      { field: 'g', value: 'w', references: [] },
      { field: 'h', value: 'x', references: [] },
      { field: 'i', value: 'y', references: [], referenceCount: 0 },
    ])
  })

  it('ignore chaque forme invalide', () => {
    const base = { field: 'f', value: 'v', references: ['a'] }
    expect(
      schemaDuplicatesOf({
        duplicates: [
          null,
          'x',
          [],
          { ...base, field: 1 },
          { ...base, value: 2 },
          { ...base, references: 'a' },
          { ...base, references: ['a', 3] },
          { field: 'f', value: 'v' },
          { value: 'v', references: [] },
          { field: 'f', references: [] },
        ],
      }),
    ).toEqual([])
    expect(schemaDuplicatesOf({ duplicates: {} })).toEqual([])
    expect(schemaDuplicatesOf({})).toEqual([])
  })
})

describe('resolveApiBaseUrl', () => {
  it('prend le premier segment du chemin, ou rien à la racine', () => {
    expect(resolveApiBaseUrl('http://h/tenant/a/b/')).toBe('/tenant')
    expect(resolveApiBaseUrl('http://h/')).toBe('')
    expect(resolveApiBaseUrl('/')).toBe('')
    expect(resolveApiBaseUrl('http://[bad')).toBe('')
  })

  it('lit le document courant par défaut', () => {
    expect(resolveApiBaseUrl()).toBe('')
    vi.stubGlobal('document', { baseURI: 'http://h/acme/x' })
    expect(resolveApiBaseUrl()).toBe('/acme')
    vi.stubGlobal('document', undefined)
    expect(resolveApiBaseUrl()).toBe('')
    vi.unstubAllGlobals()
  })
})

describe('apiContextPath', () => {
  afterEach(() => {
    axios.defaults.baseURL = undefined
  })
  it('retire la barre finale, ou renvoie vide', () => {
    axios.defaults.baseURL = '/ctx/'
    expect(apiContextPath()).toBe('/ctx')
    axios.defaults.baseURL = '/ctx'
    expect(apiContextPath()).toBe('/ctx')
    axios.defaults.baseURL = ''
    expect(apiContextPath()).toBe('')
    axios.defaults.baseURL = undefined
    expect(apiContextPath()).toBe('')
  })
})

describe('configureHttpClient', () => {
  beforeEach(() => {
    axios.defaults.baseURL = undefined
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    axios.defaults.baseURL = undefined
  })

  it('pose le préfixe de contexte seulement quand il y en a un', () => {
    configureHttpClient()
    expect(axios.defaults.baseURL).toBeUndefined()
    vi.stubGlobal('document', { baseURI: 'http://h/acme/' })
    configureHttpClient()
    expect(axios.defaults.baseURL).toBe('/acme')
  })

  it('remplace l’intercepteur précédent au lieu d’en empiler', () => {
    const eject = vi.spyOn(axios.interceptors.request, 'eject')
    const use = vi.spyOn(axios.interceptors.request, 'use')
    configureHttpClient()
    const afterFirst = eject.mock.calls.length
    configureHttpClient()
    expect(eject.mock.calls.length).toBe(afterFirst + 1)
    expect(eject.mock.calls.at(-1)![0]).toBe(use.mock.results.at(-2)!.value)
  })
})

describe('toProblemDetail', () => {
  it('reprend le corps et le statut HTTP quand le corps n’en a pas', () => {
    expect(toProblemDetail({ response: { data: { detail: 'd' }, status: 409 } })).toEqual({ detail: 'd', status: 409 })
    expect(toProblemDetail({ response: { data: { detail: 'd', status: 400 }, status: 409 } })).toEqual({ detail: 'd', status: 400 })
  })

  it('un corps non objet ou absent donne une erreur générique', () => {
    expect(toProblemDetail({ message: 'm', response: { data: 'texte', status: 502 } })).toEqual({
      title: 'Request failed',
      detail: 'm',
      status: 502,
    })
    expect(toProblemDetail({ message: 'm' })).toEqual({ title: 'Request failed', detail: 'm', status: undefined })
    expect(toProblemDetail(undefined)).toEqual({ title: 'Request failed', detail: 'Unknown error', status: undefined })
    expect(toProblemDetail(null).detail).toBe('Unknown error')
    expect(toProblemDetail({ response: { data: '', status: 500 } }).title).toBe('Request failed')
  })
})

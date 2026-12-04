import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { flushPromises } from '@vue/test-utils'
import { useNotificationsStore } from './notifications'
import * as api from '@/api/notifications'
import { asPage } from '@/api/page'

vi.mock('@/api/notifications')

class FakeES {
  static all: FakeES[] = []
  listeners = new Map<string, (event: MessageEvent) => void>()
  onmessage: ((event: MessageEvent) => void) | null = null
  onopen: (() => void) | null = null
  onerror: (() => void) | null = null
  close = vi.fn()
  constructor(
    public url: string,
    public init?: { withCredentials?: boolean },
  ) {
    FakeES.all.push(this)
  }
  addEventListener(type: string, l: (event: MessageEvent) => void) {
    this.listeners.set(type, l)
  }
  static get latest() {
    return FakeES.all[FakeES.all.length - 1]
  }
}

const dto = (id: string, extra: Record<string, unknown> = {}) =>
  ({ id, payload: { title: `T${id}`, body: `B${id}` }, createdAt: 'c', readAt: null, read: false, ...extra }) as never
const msg = (data: string) => ({ data }) as MessageEvent

beforeEach(() => {
  FakeES.all = []
  setActivePinia(createPinia())
  vi.resetAllMocks()
  vi.useFakeTimers()
  vi.stubGlobal('EventSource', FakeES)
  vi.mocked(api.listNotifications).mockResolvedValue(asPage([]))
  vi.mocked(api.getUnreadCount).mockResolvedValue(0)
  vi.mocked(api.markNotificationRead).mockResolvedValue(undefined)
  vi.mocked(api.markAllNotificationsRead).mockResolvedValue(undefined)
})
afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('état initial et connexion', () => {
  it('démarre vide', () => {
    const s = useNotificationsStore()
    expect([s.items, s.connected, s.failed, s.unreadCount, s.hasMore]).toEqual([[], false, false, 0, false])
  })

  it('ouvre le flux avec les identifiants, bascule connected à l’ouverture', async () => {
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    expect(FakeES.all).toHaveLength(1)
    expect(FakeES.latest.url).toMatch(/\/api\/notifications\/stream$/)
    expect(FakeES.latest.url).not.toBe('')
    expect(FakeES.latest.init).toEqual({ withCredentials: true })
    s.failed = true
    FakeES.latest.onopen!()
    expect(s.connected).toBe(true)
    expect(s.failed).toBe(false)
  })

  it('un second connect() sans force réutilise le flux, mais relance la lecture seulement une fois', async () => {
    const s = useNotificationsStore()
    s.connect()
    s.connect()
    await flushPromises()
    expect(FakeES.all).toHaveLength(1)
    expect(api.listNotifications).toHaveBeenCalledTimes(1)
  })

  it('efface failed et reprend après un disconnect', async () => {
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    s.failed = true
    s.disconnect()
    s.connect()
    await flushPromises()
    expect(s.failed).toBe(false)
    expect(FakeES.all).toHaveLength(2)
  })

  it('ferme le flux précédent quand il en ouvre un nouveau', async () => {
    const s = useNotificationsStore()
    s.connect()
    const first = FakeES.latest
    s.connect(true)
    expect(first.close).toHaveBeenCalledTimes(1)
    expect(FakeES.all).toHaveLength(2)
  })

  it('une erreur de flux : déconnecte, ferme, relance la lecture REST et se reconnecte après 5 s', async () => {
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    FakeES.latest.onopen!()
    const first = FakeES.latest
    vi.mocked(api.listNotifications).mockClear()
    first.onerror!()
    expect(s.connected).toBe(false)
    expect(s.failed).toBe(true)
    expect(first.close).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(4_999)
    expect(FakeES.all).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(FakeES.all).toHaveLength(2)
    expect(s.failed).toBe(false)
    await flushPromises()
    expect(api.listNotifications).toHaveBeenCalledTimes(1)
  })

  it('une seule reconnexion programmée à la fois ; aucune après disconnect', async () => {
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    const first = FakeES.latest
    first.onerror!()
    first.onerror!()
    await vi.advanceTimersByTimeAsync(5_000)
    expect(FakeES.all).toHaveLength(2)

    FakeES.latest.onerror!()
    s.disconnect()
    await vi.advanceTimersByTimeAsync(10_000)
    expect(FakeES.all).toHaveLength(2)
    expect(s.connected).toBe(false)
  })

  it('une erreur après disconnect ne reprogramme rien', async () => {
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    const es = FakeES.latest
    s.disconnect()
    es.onerror!()
    await vi.advanceTimersByTimeAsync(10_000)
    expect(FakeES.all).toHaveLength(1)
    expect(s.failed).toBe(false)
  })

  it('disconnect ferme le flux et annule la reconnexion', async () => {
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    FakeES.latest.onopen!()
    const es = FakeES.latest
    const clear = vi.spyOn(globalThis, 'clearTimeout')
    s.disconnect()
    expect(es.close).toHaveBeenCalledTimes(1)
    expect(s.connected).toBe(false)
    expect(clear).not.toHaveBeenCalled()
    s.disconnect()
    es.onerror = null
    // avec une reconnexion en attente
    s.connect()
    FakeES.latest.onerror!()
    clear.mockClear()
    s.disconnect()
    expect(clear).toHaveBeenCalledTimes(1)
  })

  it('un flux impossible à ouvrir marque failed et se reconnecte', async () => {
    let n = 0
    vi.stubGlobal(
      'EventSource',
      class {
        constructor() {
          n += 1
          if (n === 1) throw new Error('no SSE')
          Object.assign(this, { addEventListener() {}, close() {} })
        }
      },
    )
    const s = useNotificationsStore()
    s.connected = true
    s.connect()
    await flushPromises()
    expect(s.failed).toBe(true)
    expect(s.connected).toBe(false)
    await vi.advanceTimersByTimeAsync(5_000)
    expect(n).toBe(2)
  })
})

describe('réception d’événements', () => {
  async function connected() {
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    return s
  }

  it('lit un JSON à plat par onmessage', async () => {
    const s = await connected()
    FakeES.latest.onmessage!(msg(JSON.stringify({ id: 'x', title: 'Titre', body: 'Corps', createdAt: 'CA' })))
    expect(s.items[0]).toMatchObject({ id: 'x', title: 'Titre', body: 'Corps', createdAt: 'CA', read: false })
    expect(s.items[0].raw).toEqual({ id: 'x', title: 'Titre', body: 'Corps', createdAt: 'CA' })
    expect(s.unreadCount).toBe(1)
  })

  it('préfère le contenu imbriqué, puis les champs à plat, puis message, puis le texte brut', async () => {
    const s = await connected()
    const es = FakeES.latest
    es.onmessage!(msg(JSON.stringify({ id: 'a', payload: { title: 'N', body: 'NB' }, title: 'F', body: 'FB' })))
    expect(s.items[0]).toMatchObject({ title: 'N', body: 'NB' })
    es.onmessage!(msg(JSON.stringify({ id: 'b', payload: { title: 'N' }, body: 'FB', message: 'M' })))
    expect(s.items[0]).toMatchObject({ title: 'N', body: 'FB' })
    es.onmessage!(msg(JSON.stringify({ id: 'c', payload: { body: 'NB' }, title: 'F', body: 'FB' })))
    expect(s.items[0]).toMatchObject({ title: 'F', body: 'NB' })
    es.onmessage!(msg(JSON.stringify({ id: 'd', message: 'M' })))
    expect(s.items[0]).toMatchObject({ title: 'Notification', body: 'M' })
    const raw = JSON.stringify({ id: 'e' })
    es.onmessage!(msg(raw))
    expect(s.items[0]).toMatchObject({ title: 'Notification', body: raw })
    es.onmessage!(msg(JSON.stringify({ id: 'f', payload: 'texte', body: 'FB' })))
    expect(s.items[0]).toMatchObject({ body: 'FB' })
    es.onmessage!(msg(JSON.stringify({ id: 'g', payload: null, body: 'FB' })))
    expect(s.items[0]).toMatchObject({ body: 'FB' })
  })

  it('traite un texte non JSON comme le corps', async () => {
    const s = await connected()
    FakeES.latest.onmessage!(msg('simple texte'))
    expect(s.items[0]).toMatchObject({ title: 'Notification', body: 'simple texte' })
    expect(s.items[0].raw).toEqual({ body: 'simple texte' })
    expect(s.items[0].id).toMatch(/^[0-9a-f-]{36}$/)
  })

  it('date : at, puis createdAt, puis maintenant', async () => {
    const s = await connected()
    const es = FakeES.latest
    es.onmessage!(msg(JSON.stringify({ id: 'a', at: 'AT', createdAt: 'CA' })))
    expect(s.items[0].createdAt).toBe('AT')
    es.onmessage!(msg(JSON.stringify({ id: 'b', createdAt: 'CA' })))
    expect(s.items[0].createdAt).toBe('CA')
    vi.setSystemTime(new Date('2026-01-02T03:04:05.000Z'))
    es.onmessage!(msg(JSON.stringify({ id: 'c' })))
    expect(s.items[0].createdAt).toBe('2026-01-02T03:04:05.000Z')
  })

  it('écoute aussi l’événement nommé « notification » et ignore un doublon', async () => {
    const s = await connected()
    const named = FakeES.latest.listeners.get('notification')!
    named(msg(JSON.stringify({ id: 'n1', title: 'A' })))
    named(msg(JSON.stringify({ id: 'n1', title: 'A' })))
    FakeES.latest.onmessage!(msg(JSON.stringify({ id: 'n1', title: 'A' })))
    expect(s.items).toHaveLength(1)
    expect(s.unreadCount).toBe(1)
    named(msg(JSON.stringify({ id: 'n2' })))
    expect(s.items.map((n) => n.id)).toEqual(['n2', 'n1'])
    expect(s.unreadCount).toBe(2)
  })
})

describe('lecture REST', () => {
  it('fusionne sans écraser un événement arrivé pendant la lecture, et compte au plus haut', async () => {
    let release: (v: never) => void = () => {}
    vi.mocked(api.listNotifications).mockReturnValueOnce(new Promise((r) => (release = r as never)))
    vi.mocked(api.getUnreadCount).mockResolvedValue(1)
    const s = useNotificationsStore()
    s.connect()
    FakeES.latest.onmessage!(msg(JSON.stringify({ id: 'live', title: 'L' })))
    FakeES.latest.onmessage!(msg(JSON.stringify({ id: 'live2', title: 'L2' })))
    release({ ...asPage([dto('live'), dto('old', { read: true })]), totalPages: 1 } as never)
    await flushPromises()
    expect(s.items.map((n) => n.id)).toEqual(['live2', 'live', 'old'])
    expect(s.unreadCount).toBe(2)
    expect(s.hasMore).toBe(false)
  })

  it('le total serveur l’emporte quand il est plus haut ; demande la première page de 20', async () => {
    vi.mocked(api.listNotifications).mockResolvedValue({ ...asPage([dto('a'), dto('b', { read: true })]), totalPages: 2 })
    vi.mocked(api.getUnreadCount).mockResolvedValue(7)
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    expect(api.listNotifications).toHaveBeenCalledWith({ page: 0, size: 20 })
    expect(s.unreadCount).toBe(7)
    expect(s.hasMore).toBe(true)
    expect(s.items[0]).toMatchObject({ id: 'a', title: 'Ta', body: 'Ba', createdAt: 'c', read: false })
  })

  it('titre et corps par défaut quand la charge est vide ou absente', async () => {
    vi.mocked(api.listNotifications).mockResolvedValue(asPage([dto('a', { payload: {} }), dto('b', { payload: undefined })]))
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    expect(s.items.map((n) => [n.title, n.body])).toEqual([
      ['Notification', ''],
      ['Notification', ''],
    ])
  })

  it('un échec de lecture n’est pas fatal et se retente à la reconnexion', async () => {
    vi.mocked(api.listNotifications).mockRejectedValueOnce(new Error('KO'))
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    expect(s.items).toEqual([])
    expect(s.hasMore).toBe(false)
    s.connect(true)
    await flushPromises()
    expect(api.listNotifications).toHaveBeenCalledTimes(2)
  })

  it('ne relit pas tant que la première lecture a réussi', async () => {
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    s.connect(true)
    await flushPromises()
    expect(api.listNotifications).toHaveBeenCalledTimes(1)
  })
})

describe('loadMore', () => {
  it('ne fait rien sans page suivante', async () => {
    const s = useNotificationsStore()
    await s.loadMore()
    expect(api.listNotifications).not.toHaveBeenCalled()
  })

  it('charge la page suivante sans doublon et suit le total des pages', async () => {
    vi.mocked(api.listNotifications)
      .mockResolvedValueOnce({ ...asPage([dto('a')]), totalPages: 3 })
      .mockResolvedValueOnce({ ...asPage([dto('a'), dto('b')]), totalPages: 3 })
      .mockResolvedValueOnce({ ...asPage([dto('c')]), totalPages: 3 })
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    await s.loadMore()
    expect(api.listNotifications).toHaveBeenLastCalledWith({ page: 1, size: 20 })
    expect(s.items.map((n) => n.id)).toEqual(['a', 'b'])
    expect(s.hasMore).toBe(true)
    await s.loadMore()
    expect(api.listNotifications).toHaveBeenLastCalledWith({ page: 2, size: 20 })
    expect(s.items.map((n) => n.id)).toEqual(['a', 'b', 'c'])
    expect(s.hasMore).toBe(false)
    await s.loadMore()
    expect(api.listNotifications).toHaveBeenCalledTimes(3)
  })

  it('un échec laisse l’action disponible', async () => {
    vi.mocked(api.listNotifications).mockResolvedValueOnce({ ...asPage([dto('a')]), totalPages: 2 })
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    vi.mocked(api.listNotifications).mockRejectedValueOnce(new Error('KO'))
    await s.loadMore()
    expect(s.hasMore).toBe(true)
    expect(s.items).toHaveLength(1)
  })
})

describe('marquage lu', () => {
  async function loaded(count = 2, items = [dto('a'), dto('b', { read: true })]) {
    vi.mocked(api.listNotifications).mockResolvedValue(asPage(items))
    vi.mocked(api.getUnreadCount).mockResolvedValue(count)
    setActivePinia(createPinia())
    const s = useNotificationsStore()
    s.connect()
    await flushPromises()
    return s
  }

  it('markRead : met à jour localement et côté serveur, ignore l’inconnu et le déjà lu', async () => {
    const s = await loaded()
    await s.markRead('a')
    expect(api.markNotificationRead).toHaveBeenCalledWith('a')
    expect(s.items[0].read).toBe(true)
    expect(s.unreadCount).toBe(1)
    await s.markRead('a')
    await s.markRead('b')
    await s.markRead('zzz')
    expect(api.markNotificationRead).toHaveBeenCalledTimes(1)
    expect(s.unreadCount).toBe(1)
  })

  it('markRead : le compteur ne passe pas sous zéro, et revient en arrière si le serveur refuse', async () => {
    const s = await loaded(0, [dto('a')])
    expect(s.unreadCount).toBe(1) // maximum entre le serveur (0) et les non lus chargés (1)
    s.unreadCount = 0
    await s.markRead('a')
    expect(s.unreadCount).toBe(0)

    const t = await loaded(1, [dto('x')])
    vi.mocked(api.markNotificationRead).mockRejectedValueOnce(new Error('KO'))
    await t.markRead('x')
    expect(t.items.find((n) => n.id === 'x')!.read).toBe(false)
    expect(t.unreadCount).toBe(1)
  })

  it('markAllRead : sans non lus, n’appelle pas le serveur', async () => {
    const s = await loaded(0, [dto('b', { read: true })])
    await s.markAllRead()
    expect(api.markAllNotificationsRead).not.toHaveBeenCalled()
  })

  it('markAllRead : marque tout lu, même si seuls des non lus hors page existent', async () => {
    const s = await loaded(5, [dto('a'), dto('b', { read: true })])
    await s.markAllRead()
    expect(api.markAllNotificationsRead).toHaveBeenCalledTimes(1)
    expect(s.items.every((n) => n.read)).toBe(true)
    expect(s.unreadCount).toBe(0)

    const t = await loaded(3, [dto('r', { read: true })])
    await t.markAllRead()
    expect(api.markAllNotificationsRead).toHaveBeenCalledTimes(2)
    expect(t.unreadCount).toBe(0)
  })

  it('markAllRead : restaure les non lus et le compteur si le serveur refuse', async () => {
    const s = await loaded(4, [dto('a'), dto('b', { read: true }), dto('c')])
    vi.mocked(api.markAllNotificationsRead).mockRejectedValueOnce(new Error('KO'))
    await s.markAllRead()
    expect(s.items.map((n) => n.read)).toEqual([false, true, false])
    expect(s.unreadCount).toBe(4)
  })
})

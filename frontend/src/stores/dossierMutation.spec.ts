import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { resolveVisualizationLinkId, useDossierStore } from './dossier'
import * as dossiersApi from '@/api/dossiers'
import * as typesApi from '@/api/dossierTypes'
import * as workflowsApi from '@/api/workflows'
import * as elementsApi from '@/api/elements'
import * as incidentsApi from '@/api/incidents'
import { asPage } from '@/api/page'
import type { WorkflowLink } from '@/api/types'
import { i18n } from '@/i18n'

vi.mock('@/api/dossiers')
vi.mock('@/api/dossierTypes')
vi.mock('@/api/workflows')
vi.mock('@/api/tasks')
vi.mock('@/api/elements')
vi.mock('@/api/incidents')

const link = (id: string, sequence: number, extra: Partial<WorkflowLink> = {}) =>
  ({ id, sequence, processInstanceId: `pi-${id}`, endedAt: null, ...extra }) as unknown as WorkflowLink

const dossierOf = (extra: Record<string, unknown> = {}) =>
  ({ id: 'd1', dossierTypeCode: 'T', version: 4, currentWorkflowLinkId: null, ...extra }) as never

function wire(opts: { links?: WorkflowLink[]; totalPages?: number; current?: string | null } = {}) {
  vi.mocked(dossiersApi.getDossierById).mockResolvedValue(dossierOf({ currentWorkflowLinkId: opts.current ?? null }))
  vi.mocked(dossiersApi.getDossierByRef).mockResolvedValue(dossierOf({ currentWorkflowLinkId: opts.current ?? null }))
  vi.mocked(typesApi.getDossierType).mockResolvedValue({ code: 'T' } as never)
  vi.mocked(dossiersApi.listDossierWorkflows).mockResolvedValue({
    ...asPage(opts.links ?? []),
    totalPages: opts.totalPages ?? 1,
  })
  vi.mocked(dossiersApi.listDossierElements).mockResolvedValue(asPage([]))
  vi.mocked(dossiersApi.listDossierRelations).mockResolvedValue([])
  vi.mocked(workflowsApi.getWorkflowDiagram).mockResolvedValue({ nodes: [] } as never)
  vi.mocked(workflowsApi.getWorkflowHistory).mockResolvedValue(asPage([]))
  vi.mocked(workflowsApi.getWorkflowTasks).mockResolvedValue(asPage([]))
  vi.mocked(incidentsApi.listLinkIncidents).mockResolvedValue([])
}

beforeEach(() => {
  setActivePinia(createPinia())
  vi.resetAllMocks()
})

describe('resolveVisualizationLinkId', () => {
  it('préfère le lien courant, puis le lien actif, puis le plus récent', () => {
    expect(resolveVisualizationLinkId('cur', [link('a', 1)])).toBe('cur')
    const links = [link('ended', 9, { endedAt: 'x' } as never), link('active', 1), link('no-pi', 12, { processInstanceId: null } as never)]
    expect(resolveVisualizationLinkId(null, links)).toBe('active')
    // un lien actif sans instance n'est pas visualisable
    expect(resolveVisualizationLinkId(null, [link('np', 5, { processInstanceId: null } as never), link('e', 2, { endedAt: 'x' } as never)])).toBe('e')
    expect(resolveVisualizationLinkId(undefined, [])).toBeNull()
  })

  it('choisit la plus grande séquence parmi les liens terminés, quel que soit l’ordre', () => {
    const ended = (id: string, seq: number) => link(id, seq, { endedAt: 'x' } as never)
    expect(resolveVisualizationLinkId(null, [ended('a', 1), ended('c', 3), ended('b', 2)])).toBe('c')
    expect(resolveVisualizationLinkId(null, [ended('a', 3), ended('b', 3)])).toBe('a')
  })
})

describe('état initial', () => {
  it('démarre vide', () => {
    const s = useDossierStore()
    expect(s.workflows).toEqual([])
    expect(s.elements).toEqual([])
    expect(s.relations).toEqual([])
    expect(s.history).toEqual([])
    expect(s.tasks).toEqual([])
    expect(s.assignableUsers).toEqual([])
    expect(s.incidents).toEqual([])
    expect(s.loading).toBe(false)
    expect(s.diagramUnavailable).toBe(false)
    expect(s.error).toBeNull()
    expect(s.diagram).toBeNull()
  })
})

describe('chargement', () => {
  it('bascule loading pendant le chargement par identifiant et par référence', async () => {
    wire()
    const s = useDossierStore()
    const seen: boolean[] = []
    vi.mocked(dossiersApi.getDossierById).mockImplementationOnce(async () => {
      seen.push(s.loading)
      return dossierOf()
    })
    await s.loadById('d1')
    expect(seen).toEqual([true])
    expect(s.loading).toBe(false)
    vi.mocked(dossiersApi.getDossierByRef).mockImplementationOnce(async () => {
      seen.push(s.loading)
      return dossierOf()
    })
    await s.loadByRef('DOS-1')
    expect(seen).toEqual([true, true])
    expect(s.loading).toBe(false)
  })

  it('remonte le détail du problème, sinon le message par défaut, et relance l’erreur', async () => {
    wire()
    const s = useDossierStore()
    vi.mocked(dossiersApi.getDossierById).mockRejectedValueOnce({ isAxiosError: true, response: { data: { detail: 'Introuvable' } } })
    await expect(s.loadById('d1')).rejects.toBeDefined()
    expect(s.error).toBe('Introuvable')
    expect(s.loading).toBe(false)

    vi.mocked(dossiersApi.getDossierById).mockRejectedValueOnce({ response: { data: { title: 'x' } } })
    await expect(s.loadById('d1')).rejects.toBeDefined()
    expect(s.error).toBe(i18n.global.t('common.errors.dossier'))
    expect(s.error).not.toBe('')

    vi.mocked(dossiersApi.getDossierByRef).mockRejectedValueOnce({ isAxiosError: true, response: { data: { detail: 'Ref inconnue' } } })
    await expect(s.loadByRef('X')).rejects.toBeDefined()
    expect(s.error).toBe('Ref inconnue')
    vi.mocked(dossiersApi.getDossierByRef).mockRejectedValueOnce({ response: { data: { title: 'x' } } })
    await expect(s.loadByRef('X')).rejects.toBeDefined()
    expect(s.error).toBe(i18n.global.t('common.errors.dossier'))
    expect(s.loading).toBe(false)
  })

  it('efface l’erreur précédente au rechargement', async () => {
    wire()
    const s = useDossierStore()
    vi.mocked(dossiersApi.getDossierById).mockRejectedValueOnce(new Error('x'))
    await expect(s.loadById('d1')).rejects.toThrow()
    await s.loadById('d1')
    expect(s.error).toBeNull()
  })

  it('recharge les relations et réinitialise la visualisation', async () => {
    wire()
    vi.mocked(dossiersApi.listDossierRelations).mockResolvedValue([{ id: 'r1' }] as never)
    const s = useDossierStore()
    s.history = [{ id: 'old' }] as never
    s.tasks = [{ id: 'old' }] as never
    s.incidents = [{ id: 'old' }] as never
    s.diagramUnavailable = true
    s.historyPage = 3
    s.historyTotalPages = 4
    s.tasksPage = 3
    s.tasksTotalPages = 4
    await s.loadById('d1')
    expect(s.relations).toEqual([{ id: 'r1' }])
    expect(s.history).toEqual([])
    expect(s.tasks).toEqual([])
    expect(s.incidents).toEqual([])
    expect(s.diagramUnavailable).toBe(false)
    expect([s.historyPage, s.historyTotalPages, s.tasksPage, s.tasksTotalPages]).toEqual([0, 0, 0, 0])
    expect(s.currentLinkId).toBeNull()
    expect(s.diagram).toBeNull()
    expect(workflowsApi.getWorkflowDiagram).not.toHaveBeenCalled()
  })

  it('visualise le lien courant du dossier', async () => {
    wire({ current: 'cur', links: [link('cur', 1)] })
    const s = useDossierStore()
    await s.loadById('d1')
    expect(s.currentLinkId).toBe('cur')
    expect(workflowsApi.getWorkflowDiagram).toHaveBeenCalledWith('cur')
    expect(workflowsApi.getWorkflowTasks).toHaveBeenCalledWith('cur', { page: 0, size: 20 })
    expect(workflowsApi.getWorkflowHistory).toHaveBeenCalledWith('cur', { page: 0, size: 20 })
  })

  it('choisit le lien actif de la page, pas un lien terminé ni un autre lien', async () => {
    wire({ links: [link('ended', 9, { endedAt: 'x' } as never), link('active', 1)] })
    const s = useDossierStore()
    await s.loadById('d1')
    expect(s.currentLinkId).toBe('active')
  })

  it('sans lien actif : lit la dernière page quand il y en a plusieurs, pas quand il n’y en a qu’une', async () => {
    const ended = (id: string, seq: number) => link(id, seq, { endedAt: 'x' } as never)
    wire({ links: [ended('first', 1)], totalPages: 3 })
    vi.mocked(dossiersApi.listDossierWorkflows)
      .mockResolvedValueOnce({ ...asPage([ended('first', 1)]), totalPages: 3 })
      .mockResolvedValueOnce({ ...asPage([ended('last', 7)]), totalPages: 3 })
    const s = useDossierStore()
    await s.loadById('d1')
    expect(dossiersApi.listDossierWorkflows).toHaveBeenLastCalledWith('d1', { page: 2, size: 20 })
    expect(s.currentLinkId).toBe('last')

    vi.mocked(dossiersApi.listDossierWorkflows).mockReset()
    vi.mocked(dossiersApi.listDossierWorkflows).mockResolvedValue({ ...asPage([ended('only', 1)]), totalPages: 1 })
    await s.loadById('d1')
    expect(dossiersApi.listDossierWorkflows).toHaveBeenCalledTimes(1)
    expect(s.currentLinkId).toBe('only')

    vi.mocked(dossiersApi.listDossierWorkflows).mockReset()
    vi.mocked(dossiersApi.listDossierWorkflows).mockResolvedValue({ ...asPage([ended('a', 1), ended('b', 1)]), totalPages: 0 })
    await s.loadById('d1')
    expect(dossiersApi.listDossierWorkflows).toHaveBeenCalledTimes(1)
  })

  it('un lien dont l’identifiant diffère de celui retenu n’est pas pris pour actif', async () => {
    // le plus récent (séquence 5) est terminé ; l’actif sans instance ne compte pas
    wire({ links: [link('act-no-pi', 9, { processInstanceId: null } as never), link('e5', 5, { endedAt: 'x' } as never)], totalPages: 1 })
    const s = useDossierStore()
    await s.loadById('d1')
    expect(s.currentLinkId).toBe('e5')
  })
})

describe('pagination et lectures concurrentes', () => {
  it('ignore les pages sans dossier chargé', async () => {
    const s = useDossierStore()
    await s.loadElementsPage()
    await s.loadWorkflowsPage()
    expect(dossiersApi.listDossierElements).not.toHaveBeenCalled()
    expect(dossiersApi.listDossierWorkflows).not.toHaveBeenCalled()
    await s.loadHistoryPage()
    await s.loadTasksPage()
    expect(workflowsApi.getWorkflowHistory).not.toHaveBeenCalled()
    expect(workflowsApi.getWorkflowTasks).not.toHaveBeenCalled()
  })

  it('stocke page et total des pages demandées', async () => {
    wire({ current: 'cur', links: [link('cur', 1)] })
    const s = useDossierStore()
    await s.loadById('d1')
    vi.mocked(workflowsApi.getWorkflowTasks).mockResolvedValue({ ...asPage([{ id: 't' } as never]), page: 2, totalPages: 5 })
    await s.loadTasksPage(2, 7)
    expect(workflowsApi.getWorkflowTasks).toHaveBeenLastCalledWith('cur', { page: 2, size: 7 })
    expect([s.tasks.length, s.tasksPage, s.tasksTotalPages]).toEqual([1, 2, 5])
    vi.mocked(workflowsApi.getWorkflowHistory).mockResolvedValue({ ...asPage([{ id: 'h' } as never]), page: 1, totalPages: 3 })
    await s.loadHistoryPage(1, 9)
    expect(workflowsApi.getWorkflowHistory).toHaveBeenLastCalledWith('cur', { page: 1, size: 9 })
    expect([s.history.length, s.historyPage, s.historyTotalPages]).toEqual([1, 1, 3])
  })

  it('une réponse lente d’un autre lien n’écrase ni l’historique ni les tâches', async () => {
    wire({ current: 'cur', links: [link('cur', 1)] })
    const s = useDossierStore()
    await s.loadById('d1')
    let release: (v: never) => void = () => {}
    vi.mocked(workflowsApi.getWorkflowTasks).mockReturnValueOnce(new Promise((r) => (release = r as never)))
    const pending = s.loadTasksPage(0, 20)
    s.currentLinkId = 'other'
    release({ ...asPage([{ id: 'stale' }]), page: 4, totalPages: 9 } as never)
    await pending
    expect(s.tasks).toEqual([])
    expect(s.tasksPage).toBe(0)

    vi.mocked(workflowsApi.getWorkflowHistory).mockReturnValueOnce(new Promise((r) => (release = r as never)))
    s.currentLinkId = 'cur'
    const pendingH = s.loadHistoryPage(0, 20)
    s.currentLinkId = 'other'
    release({ ...asPage([{ id: 'stale' }]), page: 4, totalPages: 9 } as never)
    await pendingH
    expect(s.history).toEqual([])
    expect(s.historyTotalPages).toBe(0)
  })

  it('les incidents d’un autre lien ne remplacent pas ceux affichés', async () => {
    wire({ current: 'cur', links: [link('cur', 1)] })
    vi.mocked(incidentsApi.listLinkIncidents).mockResolvedValue([{ jobId: 'j' }] as never)
    const s = useDossierStore()
    await s.loadById('d1')
    expect(s.incidents).toEqual([{ jobId: 'j' }])
    let release: (v: never) => void = () => {}
    vi.mocked(incidentsApi.listLinkIncidents).mockReturnValueOnce(new Promise((r) => (release = r as never)))
    const pending = s.loadVisualization('cur')
    s.currentLinkId = 'other'
    release([{ jobId: 'stale' }] as never)
    await pending
    expect(s.incidents).toEqual([{ jobId: 'j' }])
  })

  it('un incident illisible ou nul laisse le bandeau vide', async () => {
    wire({ current: 'cur', links: [link('cur', 1)] })
    vi.mocked(incidentsApi.listLinkIncidents).mockResolvedValueOnce(null as never)
    const s = useDossierStore()
    await s.loadById('d1')
    expect(s.incidents).toEqual([])
    vi.mocked(incidentsApi.listLinkIncidents).mockRejectedValueOnce(new Error('403'))
    await s.loadVisualization('cur')
    expect(s.incidents).toEqual([])
  })
})

describe('visualisation en échec', () => {
  it('marque le diagramme indisponible et vide historique et tâches illisibles', async () => {
    wire({ current: 'cur', links: [link('cur', 1)] })
    const s = useDossierStore()
    await s.loadById('d1')
    s.history = [{ id: 'h' }] as never
    s.tasks = [{ id: 't' }] as never
    vi.mocked(workflowsApi.getWorkflowDiagram).mockRejectedValue(new Error('409'))
    vi.mocked(workflowsApi.getWorkflowHistory).mockRejectedValue(new Error('403'))
    vi.mocked(workflowsApi.getWorkflowTasks).mockRejectedValue(new Error('403'))
    await s.loadVisualization('cur')
    expect(s.diagramUnavailable).toBe(true)
    expect(s.diagram).toBeNull()
    expect(s.history).toEqual([])
    expect(s.tasks).toEqual([])
  })

  it('ne touche pas à l’affichage si le lien a changé entre-temps', async () => {
    wire({ current: 'cur', links: [link('cur', 1)] })
    const s = useDossierStore()
    await s.loadById('d1')
    s.history = [{ id: 'h' }] as never
    s.tasks = [{ id: 't' }] as never
    let reject: (e: unknown) => void = () => {}
    vi.mocked(workflowsApi.getWorkflowDiagram).mockReturnValueOnce(new Promise((_, r) => (reject = r)))
    vi.mocked(workflowsApi.getWorkflowHistory).mockRejectedValue(new Error('x'))
    vi.mocked(workflowsApi.getWorkflowTasks).mockRejectedValue(new Error('x'))
    const pending = s.loadVisualization('cur')
    s.currentLinkId = 'other'
    reject(new Error('late'))
    await pending
    expect(s.diagramUnavailable).toBe(false)
    expect(s.history).toEqual([{ id: 'h' }])
    expect(s.tasks).toEqual([{ id: 't' }])

    // succès tardif d'un autre lien : le diagramme affiché reste
    s.diagram = { nodes: ['kept'] } as never
    let ok: (v: unknown) => void = () => {}
    vi.mocked(workflowsApi.getWorkflowDiagram).mockReturnValueOnce(new Promise((r) => (ok = r)))
    vi.mocked(workflowsApi.getWorkflowHistory).mockResolvedValue(asPage([]))
    vi.mocked(workflowsApi.getWorkflowTasks).mockResolvedValue(asPage([]))
    const pending2 = s.loadVisualization('cur')
    s.currentLinkId = 'other'
    ok({ nodes: ['stale'] })
    await pending2
    expect(s.diagram).toEqual({ nodes: ['kept'] })
  })

  it('n’efface pas l’historique d’un autre lien quand sa lecture échoue', async () => {
    wire({ current: 'cur', links: [link('cur', 1)] })
    const s = useDossierStore()
    await s.loadById('d1')
    s.history = [{ id: 'h' }] as never
    s.tasks = [{ id: 't' }] as never
    vi.mocked(workflowsApi.getWorkflowDiagram).mockRejectedValue(new Error('x'))
    let failH: (e: unknown) => void = () => {}
    let failT: (e: unknown) => void = () => {}
    vi.mocked(workflowsApi.getWorkflowHistory).mockResolvedValueOnce(asPage([])).mockReturnValueOnce(new Promise((_, r) => (failH = r)))
    vi.mocked(workflowsApi.getWorkflowTasks).mockResolvedValueOnce(asPage([])).mockReturnValueOnce(new Promise((_, r) => (failT = r)))
    const pending = s.loadVisualization('cur')
    await vi.waitFor(() => expect(workflowsApi.getWorkflowHistory).toHaveBeenCalledTimes(3))
    s.history = [{ id: 'h' }] as never
    s.currentLinkId = 'other'
    failH(new Error('x'))
    await vi.waitFor(() => expect(workflowsApi.getWorkflowTasks).toHaveBeenCalledTimes(3))
    s.tasks = [{ id: 't' }] as never
    failT(new Error('x'))
    await pending
    expect(s.history).toEqual([{ id: 'h' }])
    expect(s.tasks).toEqual([{ id: 't' }])
  })
})

describe('rejeu d’un incident', () => {
  it('recharge puis relit deux fois tant que le lien reste affiché, et annule les relectures précédentes', async () => {
    vi.useFakeTimers()
    try {
      wire({ current: 'cur', links: [link('cur', 1)] })
      vi.mocked(incidentsApi.retryIncident).mockResolvedValue(undefined as never)
      const s = useDossierStore()
      await s.loadById('d1')
      vi.mocked(workflowsApi.getWorkflowDiagram).mockClear()
      await s.retryIncident('cur', 'j1')
      expect(incidentsApi.retryIncident).toHaveBeenCalledWith('cur', 'j1')
      expect(workflowsApi.getWorkflowDiagram).toHaveBeenCalledTimes(1)
      await vi.advanceTimersByTimeAsync(4_999)
      expect(workflowsApi.getWorkflowDiagram).toHaveBeenCalledTimes(1)
      await vi.advanceTimersByTimeAsync(1)
      expect(workflowsApi.getWorkflowDiagram).toHaveBeenCalledTimes(2)
      await vi.advanceTimersByTimeAsync(9_999)
      expect(workflowsApi.getWorkflowDiagram).toHaveBeenCalledTimes(2)
      await vi.advanceTimersByTimeAsync(1)
      expect(workflowsApi.getWorkflowDiagram).toHaveBeenCalledTimes(3)

      // un second rejeu annule les relectures du premier
      vi.mocked(workflowsApi.getWorkflowDiagram).mockClear()
      await s.retryIncident('cur', 'j2')
      await s.retryIncident('cur', 'j3')
      expect(workflowsApi.getWorkflowDiagram).toHaveBeenCalledTimes(2)
      await vi.advanceTimersByTimeAsync(20_000)
      expect(workflowsApi.getWorkflowDiagram).toHaveBeenCalledTimes(4)

      // lien changé : plus de relecture
      vi.mocked(workflowsApi.getWorkflowDiagram).mockClear()
      await s.retryIncident('cur', 'j4')
      s.currentLinkId = 'other'
      await vi.advanceTimersByTimeAsync(20_000)
      expect(workflowsApi.getWorkflowDiagram).toHaveBeenCalledTimes(1)
    } finally {
      vi.useRealTimers()
    }
  })
})

describe('actions sur le dossier', () => {
  it('exigent un dossier chargé', async () => {
    const s = useDossierStore()
    await expect(s.linkDossier('x', 'LINKED')).rejects.toThrow('No dossier loaded')
    await expect(s.addElement('NOTE', 'l', {})).rejects.toThrow('No dossier loaded')
    await expect(s.addAttachment(new File([], 'f'), 'l')).rejects.toThrow('No dossier loaded')
    await expect(s.classifyElement('e', null)).rejects.toThrow('No dossier loaded')
    await expect(s.startWorkflow('k')).rejects.toThrow('No dossier loaded')
    await s.patchStatus('OUVERT')
    await s.patchFields({ a: 1 })
    await s.complete('t')
    expect(dossiersApi.updateDossierStatus).not.toHaveBeenCalled()
    expect(dossiersApi.updateDossierFields).not.toHaveBeenCalled()
    expect(dossiersApi.getDossierById).not.toHaveBeenCalled()
  })

  it('met la relation créée en tête sans doublon', async () => {
    wire()
    const s = useDossierStore()
    await s.loadById('d1')
    s.relations = [{ id: 'a' }, { id: 'r' }, { id: 'b' }] as never
    vi.mocked(dossiersApi.createDossierRelation).mockResolvedValue({ id: 'r', v: 2 } as never)
    await s.linkDossier('t', 'LINKED')
    expect(dossiersApi.createDossierRelation).toHaveBeenCalledWith('d1', { targetDossierId: 't', type: 'LINKED' })
    expect(s.relations).toEqual([{ id: 'r', v: 2 }, { id: 'a' }, { id: 'b' }])
  })

  it('ajoute les éléments et remplace l’élément reclassé seulement', async () => {
    wire()
    const s = useDossierStore()
    await s.loadById('d1')
    vi.mocked(dossiersApi.addDossierElement).mockResolvedValue({ id: 'n' } as never)
    await s.addElement('NOTE', 'lab', { k: 1 })
    expect(dossiersApi.addDossierElement).toHaveBeenCalledWith('d1', { type: 'NOTE', label: 'lab', metadata: { k: 1 } })
    vi.mocked(elementsApi.uploadAttachment).mockResolvedValue({ id: 'u' } as never)
    const f = new File([], 'f')
    await s.addAttachment(f, 'lab', 'P')
    expect(elementsApi.uploadAttachment).toHaveBeenCalledWith('d1', f, 'lab', 'P')
    expect(s.elements.map((e) => e.id)).toEqual(['n', 'u'])
    vi.mocked(elementsApi.classifyAttachment).mockResolvedValue({ id: 'u', piece: 'new' } as never)
    await s.classifyElement('u', 'P2')
    expect(elementsApi.classifyAttachment).toHaveBeenCalledWith('d1', 'u', 'P2')
    expect(s.elements).toEqual([{ id: 'n' }, { id: 'u', piece: 'new' }])
  })

  it('transmet la version courante lors d’un changement de statut ou de champs', async () => {
    wire()
    const s = useDossierStore()
    await s.loadById('d1')
    vi.mocked(dossiersApi.updateDossierStatus).mockResolvedValue(dossierOf({ status: 'OUVERT' }))
    await s.patchStatus('OUVERT')
    expect(dossiersApi.updateDossierStatus).toHaveBeenCalledWith('d1', 'OUVERT', 4)
    vi.mocked(dossiersApi.updateDossierFields).mockResolvedValue(dossierOf({ version: 5 }))
    await s.patchFields({ a: 1 })
    expect(dossiersApi.updateDossierFields).toHaveBeenCalledWith('d1', { a: 1 }, 4)
    expect(s.dossier?.version).toBe(5)
  })

  it('démarre un workflow avec une clé d’idempotence puis recharge ; termine une tâche puis recharge', async () => {
    wire()
    const s = useDossierStore()
    await s.loadById('d1')
    vi.mocked(dossiersApi.startDossierWorkflow).mockResolvedValue({ id: 'l' } as never)
    const out = await s.startWorkflow('proc', { x: 1 })
    expect(out).toEqual({ id: 'l' })
    expect(dossiersApi.startDossierWorkflow).toHaveBeenCalledWith('d1', 'proc', { x: 1 }, expect.stringMatching(/^[0-9a-f-]{36}$/))
    await s.startWorkflow('proc')
    expect(vi.mocked(dossiersApi.startDossierWorkflow).mock.calls[1][2]).toEqual({})
    vi.mocked(dossiersApi.getDossierById).mockClear()
    const tasksApi = await import('@/api/tasks')
    await s.complete('t1', { ok: true })
    expect(tasksApi.completeTask).toHaveBeenCalledWith('t1', { ok: true })
    expect(dossiersApi.getDossierById).toHaveBeenCalledWith('d1')
    await s.complete('t2')
    expect(vi.mocked(tasksApi.completeTask).mock.calls[1]).toEqual(['t2', {}])
  })
})

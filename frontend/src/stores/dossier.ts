import { defineStore } from 'pinia'
import { i18n } from '@/i18n'
import { ref } from 'vue'
import {
  addDossierElement,
  createDossier,
  createDossierRelation,
  getDossierById,
  getDossierByRef,
  listDossierElements,
  listDossierRelations,
  listDossierWorkflows,
  startDossierWorkflow,
  updateDossierFields,
  updateDossierStatus,
} from '@/api/dossiers'
import { getDossierType } from '@/api/dossierTypes'
import { classifyAttachment, uploadAttachment } from '@/api/elements'
import {
  getWorkflowDiagram,
  getWorkflowHistory,
  getWorkflowTasks,
  reassignWorkflowTask,
  claimWorkflowTask,
  reassignWorkflowTaskToGroup,
  listAssignableUsers,
} from '@/api/workflows'
import { completeTask } from '@/api/tasks'
import { listLinkIncidents, retryIncident as retryIncidentApi } from '@/api/incidents'
import { toProblemDetail } from '@/api/http'
import type {
  ActivityHistoryEntry,
  AssignableUser,
  Dossier,
  DossierElementView,
  DossierRelation,
  DossierStatus,
  DossierType,
  ElementType,
  RelationType,
  WorkflowDiagram,
  WorkflowLink,
  WorkflowTaskView,
  WorkflowIncident,
} from '@/api/types'

const DEFAULT_SIZE = 20

/**
 * D-VIZ-ENDED (TODO §141) — lien à visualiser : actif (`currentWorkflowLinkId` ou sans
 * `endedAt`), sinon le plus récent (plus grand `sequence` avec une instance).
 */
export function resolveVisualizationLinkId(
  currentWorkflowLinkId: string | null | undefined,
  links: WorkflowLink[],
): string | null {
  if (currentWorkflowLinkId) return currentWorkflowLinkId
  const active = links.find((link) => !link.endedAt && !!link.processInstanceId)
  if (active) return active.id
  let latest: WorkflowLink | null = null
  for (const link of links) {
    if (!link.processInstanceId) continue
    if (!latest || link.sequence > latest.sequence) latest = link
  }
  return latest?.id ?? null
}

export const useDossierStore = defineStore('dossier', () => {
  const dossier = ref<Dossier | null>(null)
  const dossierType = ref<DossierType | null>(null)
  const workflows = ref<WorkflowLink[]>([])
  const workflowsPage = ref(0)
  const workflowsTotalPages = ref(0)
  const elements = ref<DossierElementView[]>([])
  const elementsPage = ref(0)
  const elementsTotalPages = ref(0)
  const relations = ref<DossierRelation[]>([])
  const diagram = ref<WorkflowDiagram | null>(null)
  const history = ref<ActivityHistoryEntry[]>([])
  const historyPage = ref(0)
  const historyTotalPages = ref(0)
  const tasks = ref<WorkflowTaskView[]>([])
  const assignableUsers = ref<AssignableUser[]>([])
  const tasksPage = ref(0)
  const tasksTotalPages = ref(0)
  const currentLinkId = ref<string | null>(null)
  const loading = ref(false)
  const error = ref<string | null>(null)
  const diagramUnavailable = ref(false)
  /** TODO §94 — échecs des jobs de l'exécution courante (vide si non lisible). */
  const incidents = ref<WorkflowIncident[]>([])

  async function loadById(id: string): Promise<void> {
    loading.value = true
    error.value = null
    try {
      dossier.value = await getDossierById(id)
      await refreshRelated()
    } catch (err) {
      error.value = toProblemDetail(err).detail ?? i18n.global.t('common.errors.dossier')
      throw err
    } finally {
      loading.value = false
    }
  }

  async function loadByRef(ref: string): Promise<void> {
    loading.value = true
    error.value = null
    try {
      dossier.value = await getDossierByRef(ref)
      await refreshRelated()
    } catch (err) {
      error.value = toProblemDetail(err).detail ?? i18n.global.t('common.errors.dossier')
      throw err
    } finally {
      loading.value = false
    }
  }

  async function refreshRelated(): Promise<void> {
    if (!dossier.value) return
    ;[dossierType.value] = await Promise.all([
      getDossierType(dossier.value.dossierTypeCode),
      loadWorkflowsPage(0, DEFAULT_SIZE),
      loadElementsPage(0, DEFAULT_SIZE),
      listDossierRelations(dossier.value.id).then((result) => {
        relations.value = result
      }),
    ])
    diagram.value = null
    incidents.value = []
    history.value = []
    historyPage.value = 0
    historyTotalPages.value = 0
    tasks.value = []
    tasksPage.value = 0
    tasksTotalPages.value = 0
    currentLinkId.value = null
    diagramUnavailable.value = false
    const vizLinkId = await resolveVisualizationLinkIdForDossier()
    if (vizLinkId) {
      await loadVisualization(vizLinkId)
    }
  }

  /**
   * D-VIZ-ENDED (§141) — lien à afficher. Si `currentWorkflowLinkId` est null et qu'il y a
   * plusieurs pages (ordre sequence ASC), le plus récent est sur la dernière page : on la lit
   * sans remplacer la page 0 affichée dans la liste.
   */
  async function resolveVisualizationLinkIdForDossier(): Promise<string | null> {
    if (!dossier.value) return null
    const current = dossier.value.currentWorkflowLinkId
    if (current) return current
    const onPage = resolveVisualizationLinkId(null, workflows.value)
    const activeOnPage = workflows.value.find((link) => link.id === onPage && !link.endedAt)
    if (activeOnPage) return activeOnPage.id
    if (workflowsTotalPages.value > 1) {
      const last = await listDossierWorkflows(dossier.value.id, {
        page: workflowsTotalPages.value - 1,
        size: DEFAULT_SIZE,
      })
      return resolveVisualizationLinkId(null, last.content)
    }
    return onPage
  }

  async function loadElementsPage(page = 0, size = DEFAULT_SIZE): Promise<void> {
    if (!dossier.value) return
    const result = await listDossierElements(dossier.value.id, { page, size })
    elements.value = result.content
    elementsPage.value = result.page
    elementsTotalPages.value = result.totalPages
  }

  async function loadWorkflowsPage(page = 0, size = DEFAULT_SIZE): Promise<void> {
    if (!dossier.value) return
    const result = await listDossierWorkflows(dossier.value.id, { page, size })
    workflows.value = result.content
    workflowsPage.value = result.page
    workflowsTotalPages.value = result.totalPages
  }

  async function loadHistoryPage(page = 0, size = DEFAULT_SIZE): Promise<void> {
    const linkId = currentLinkId.value
    if (!linkId) return
    const result = await getWorkflowHistory(linkId, { page, size })
    // Issue #110 — une réponse lente d'un autre lien n'écrase pas l'historique affiché.
    if (currentLinkId.value !== linkId) return
    history.value = result.content
    historyPage.value = result.page
    historyTotalPages.value = result.totalPages
  }

  async function loadTasksPage(page = 0, size = DEFAULT_SIZE): Promise<void> {
    const linkId = currentLinkId.value
    if (!linkId) return
    const result = await getWorkflowTasks(linkId, { page, size })
    // Issue #110 — une réponse lente d'un autre lien n'écrase pas les tâches affichées.
    if (currentLinkId.value !== linkId) return
    tasks.value = result.content
    tasksPage.value = result.page
    tasksTotalPages.value = result.totalPages
  }

  async function loadIncidents(linkId: string): Promise<void> {
    let found: WorkflowIncident[] = []
    try {
      found = (await listLinkIncidents(linkId)) ?? []
    } catch {
      // Lecture refusée (403) ou indisponible : le bandeau reste vide, le dossier et le diagramme s'affichent.
    }
    // Revue L6 : une réponse lente d'un autre lien n'écrase pas le bandeau du lien affiché.
    if (currentLinkId.value === linkId) incidents.value = found
  }

  /** Relectures après un rejeu : le moteur reprend le job par intervalles (~10 s). */
  const RETRY_REFRESH_DELAYS_MS = [5_000, 15_000]
  let retryRefreshTimers: ReturnType<typeof setTimeout>[] = []

  function cancelRetryRefresh(): void {
    retryRefreshTimers.forEach((timer) => clearTimeout(timer))
    retryRefreshTimers = []
  }

  /**
   * TODO §94 — rejoue un incident (dead letter) puis recharge la visualisation du lien. Juste après, le job attend
   * l'exécuteur (« nouvelle tentative prévue ») : deux relectures programmées suivent sa reprise, tant que ce lien
   * reste celui affiché.
   */
  async function retryIncident(linkId: string, jobId: string): Promise<void> {
    await retryIncidentApi(linkId, jobId)
    await loadVisualization(linkId)
    cancelRetryRefresh()
    retryRefreshTimers = RETRY_REFRESH_DELAYS_MS.map((delay) =>
      setTimeout(() => {
        if (currentLinkId.value === linkId) void loadVisualization(linkId)
      }, delay),
    )
  }

  async function loadVisualization(linkId: string): Promise<void> {
    currentLinkId.value = linkId
    const incidentsLoaded = loadIncidents(linkId)
    try {
      const [diagramResult] = await Promise.all([
        getWorkflowDiagram(linkId),
        incidentsLoaded,
        loadHistoryPage(0, DEFAULT_SIZE),
        loadTasksPage(0, DEFAULT_SIZE),
      ])
      // Issue #110 — une réponse lente d'un autre lien n'écrase pas le diagramme affiché.
      if (currentLinkId.value !== linkId) return
      diagram.value = diagramResult
      diagramUnavailable.value = false
    } catch (err) {
      // Soft-fail viz (409 sans PI, 403 non-participant, 5xx) — ne pas masquer le dossier.
      if (currentLinkId.value !== linkId) return
      diagramUnavailable.value = true
      diagram.value = null
      await loadHistoryPage(0, DEFAULT_SIZE).catch(() => {
        if (currentLinkId.value === linkId) history.value = []
      })
      await loadTasksPage(0, DEFAULT_SIZE).catch(() => {
        if (currentLinkId.value === linkId) tasks.value = []
      })
      await incidentsLoaded
      void err
    }
  }

  async function create(payload: {
    dossierTypeCode: string
    label: string
    fields: Record<string, unknown>
  }): Promise<Dossier> {
    const created = await createDossier(payload)
    dossier.value = created
    return created
  }

  async function linkDossier(targetDossierId: string, type: RelationType): Promise<DossierRelation> {
    if (!dossier.value) throw new Error('No dossier loaded')
    const created = await createDossierRelation(dossier.value.id, { targetDossierId, type })
    relations.value = [created, ...relations.value.filter((item) => item.id !== created.id)]
    return created
  }

  async function addElement(
    type: ElementType,
    label: string,
    metadata: Record<string, unknown>,
  ): Promise<DossierElementView> {
    if (!dossier.value) throw new Error('No dossier loaded')
    const created = await addDossierElement(dossier.value.id, { type, label, metadata })
    elements.value = [...elements.value, created]
    return created
  }

  async function addAttachment(file: File, label: string, pieceKey?: string | null): Promise<DossierElementView> {
    if (!dossier.value) throw new Error('No dossier loaded')
    const created = await uploadAttachment(dossier.value.id, file, label, pieceKey)
    elements.value = [...elements.value, created]
    return created
  }

  /** TODO §106 — reclasse une pièce jointe et remplace l'élément dans la liste affichée. */
  async function classifyElement(elementId: string, pieceKey: string | null): Promise<DossierElementView> {
    if (!dossier.value) throw new Error('No dossier loaded')
    const updated = await classifyAttachment(dossier.value.id, elementId, pieceKey)
    elements.value = elements.value.map((element) => (element.id === elementId ? updated : element))
    return updated
  }

  async function patchStatus(status: DossierStatus): Promise<void> {
    if (!dossier.value) return
    dossier.value = await updateDossierStatus(dossier.value.id, status, dossier.value.version)
  }

  async function patchFields(fields: Record<string, unknown>): Promise<void> {
    if (!dossier.value) return
    dossier.value = await updateDossierFields(dossier.value.id, fields, dossier.value.version)
  }

  async function startWorkflow(
    processDefinitionKey: string,
    variables: Record<string, unknown> = {},
  ): Promise<WorkflowLink> {
    if (!dossier.value) throw new Error('No dossier loaded')
    const link = await startDossierWorkflow(
      dossier.value.id,
      processDefinitionKey,
      variables,
      crypto.randomUUID(),
    )
    await loadById(dossier.value.id)
    return link
  }

  async function complete(taskId: string, variables: Record<string, unknown> = {}): Promise<void> {
    await completeTask(taskId, variables)
    if (dossier.value) await loadById(dossier.value.id)
  }

  async function reassign(linkId: string, taskId: string, assigneeId: string): Promise<void> {
    await reassignWorkflowTask(linkId, taskId, assigneeId)
    await loadVisualization(linkId)
  }

  async function claim(linkId: string, taskId: string): Promise<void> {
    await claimWorkflowTask(linkId, taskId)
    await loadVisualization(linkId)
  }

  /** TODO §114 — la note de trace s'ajoute aux éléments du dossier : on recharge aussi la liste. */
  async function reassignToGroup(linkId: string, taskId: string, groupCode: string): Promise<void> {
    await reassignWorkflowTaskToGroup(linkId, taskId, groupCode)
    await loadVisualization(linkId)
    await loadElementsPage(elementsPage.value)
  }

  async function loadAssignableUsers(linkId: string, taskId?: string): Promise<void> {
    assignableUsers.value = await (taskId ? listAssignableUsers(linkId, taskId) : listAssignableUsers(linkId))
  }

  return {
    incidents,
    retryIncident,
    dossier,
    dossierType,
    workflows,
    workflowsPage,
    workflowsTotalPages,
    elements,
    elementsPage,
    elementsTotalPages,
    relations,
    diagram,
    history,
    historyPage,
    historyTotalPages,
    tasks,
    tasksPage,
    tasksTotalPages,
    loading,
    error,
    diagramUnavailable,
    currentLinkId,
    loadById,
    loadByRef,
    loadElementsPage,
    loadWorkflowsPage,
    loadHistoryPage,
    loadTasksPage,
    create,
    linkDossier,
    addElement,
    addAttachment,
    classifyElement,
    patchStatus,
    patchFields,
    startWorkflow,
    complete,
    reassign,
    claim,
    reassignToGroup,
    assignableUsers,
    loadAssignableUsers,
    loadVisualization,
  }
})

import { beforeEach, describe, expect, it, vi } from 'vitest'
import axios from 'axios'
import {
  addBelgianFederalHolidays,
  createSource,
  createUrlSource,
  deleteSource,
  getTenantCalendar,
  previewNewSource,
  previewNewUrlSource,
  previewReload,
  previewUrlReload,
  reloadSource,
  reloadUrlSource,
  replaceTenantCalendar,
} from './tenantCalendar'
import {
  compileParcours,
  deleteParcours,
  getParcours,
  listParcours,
  previewParcours,
  saveParcours,
  type ParcoursDefinition,
} from './parcours'
import {
  getUnreadCount,
  listNotifications,
  markAllNotificationsRead,
  markNotificationRead,
} from './notifications'
import {
  applyAction,
  deleteConversation,
  dismissAction,
  getAssistantStatus,
  getConversation,
  listActions,
  listConversations,
  sendAssistantMessage,
} from './assistant'
import {
  createTaskQuestionSchema,
  deleteTaskQuestionSchema,
  getTaskQuestionSchemaForTask,
  listTaskQuestionSchemas,
  updateTaskQuestionSchema,
} from './taskQuestionSchemas'
import { DOSSIER_STATUSES, MANUAL_ELEMENT_TYPES, RELATION_TYPES } from './types'

/** Chaque appel d'API : méthode, URL, corps et paramètres exacts (rien de plus, rien de moins). */
vi.mock('axios')

const file = new File(['x'], 'cal.ics')
const definition = { statuses: [], allowedDossierStatuses: [], onStartDossierStatus: null, steps: [] } as ParcoursDefinition

function formOf(call: unknown): Record<string, unknown> {
  expect(call).toBeInstanceOf(FormData)
  return Object.fromEntries((call as FormData).entries())
}

beforeEach(() => {
  vi.mocked(axios.get).mockReset().mockResolvedValue({ data: 'got' })
  vi.mocked(axios.post).mockReset().mockResolvedValue({ data: 'posted' })
  vi.mocked(axios.put).mockReset().mockResolvedValue({ data: 'put' })
  vi.mocked(axios.patch).mockReset().mockResolvedValue({ data: 'patched' })
  vi.mocked(axios.delete).mockReset().mockResolvedValue({ data: 'deleted' })
})

describe('tenantCalendar', () => {
  it('lit, remplace et complète le calendrier', async () => {
    expect(await getTenantCalendar()).toBe('got')
    expect(axios.get).toHaveBeenCalledWith('/api/tenant/calendar')
    const payload = { zoneId: 'Europe/Brussels', weekend: 'SATURDAY_SUNDAY', entries: [] }
    expect(await replaceTenantCalendar(payload)).toBe('put')
    expect(axios.put).toHaveBeenCalledWith('/api/tenant/calendar', payload)
    expect(await addBelgianFederalHolidays()).toBe('posted')
    expect(axios.post).toHaveBeenCalledWith('/api/tenant/calendar/belgian-federal-holidays')
  })

  it('envoie les fichiers ICS en formulaire', async () => {
    expect(await previewNewSource('Fériés', file)).toBe('posted')
    let [url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect(url).toBe('/api/tenant/calendar/sources/preview')
    expect(formOf(body)).toEqual({ name: 'Fériés', file: expect.any(File) })

    await createSource('Fériés', file, 'abc')
    ;[url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect(url).toBe('/api/tenant/calendar/sources')
    expect(formOf(body)).toEqual({ name: 'Fériés', file: expect.any(File), expectedSha256: 'abc' })

    await previewReload('s 1', file)
    ;[url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect(url).toBe('/api/tenant/calendar/sources/s 1/preview')
    expect(formOf(body)).toEqual({ file: expect.any(File) })

    await reloadSource('s1', file, 'abc')
    ;[url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect(url).toBe('/api/tenant/calendar/sources/s1/reload')
    expect(formOf(body)).toEqual({ file: expect.any(File), expectedSha256: 'abc' })
  })

  it('supprime une source et gère les sources par URL', async () => {
    await deleteSource('s1')
    expect(axios.delete).toHaveBeenCalledWith('/api/tenant/calendar/sources/s1')

    await previewNewUrlSource('n', 'https://x')
    expect(axios.post).toHaveBeenLastCalledWith('/api/tenant/calendar/sources/preview', { name: 'n', url: 'https://x' })
    await createUrlSource('n', 'https://x', 'h')
    expect(axios.post).toHaveBeenLastCalledWith('/api/tenant/calendar/sources', { name: 'n', url: 'https://x', expectedSha256: 'h' })
    await previewUrlReload('s1', 'https://y')
    expect(axios.post).toHaveBeenLastCalledWith('/api/tenant/calendar/sources/s1/preview', { url: 'https://y' })
    await previewUrlReload('s1')
    expect(axios.post).toHaveBeenLastCalledWith('/api/tenant/calendar/sources/s1/preview', {})
    await previewUrlReload('s1', '')
    expect(axios.post).toHaveBeenLastCalledWith('/api/tenant/calendar/sources/s1/preview', {})
    await reloadUrlSource('s1', 'h', 'https://y')
    expect(axios.post).toHaveBeenLastCalledWith('/api/tenant/calendar/sources/s1/reload', { url: 'https://y', expectedSha256: 'h' })
    await reloadUrlSource('s1', 'h')
    expect(axios.post).toHaveBeenLastCalledWith('/api/tenant/calendar/sources/s1/reload', { url: null, expectedSha256: 'h' })
  })
})

describe('parcours', () => {
  it('liste, lit, enregistre et supprime', async () => {
    expect(await listParcours()).toBe('got')
    expect(axios.get).toHaveBeenLastCalledWith('/api/parcours')
    await getParcours('a/b')
    expect(axios.get).toHaveBeenLastCalledWith('/api/parcours/a%2Fb')
    expect(await saveParcours('a/b', 'Libellé', definition, 3)).toBe('put')
    expect(axios.put).toHaveBeenLastCalledWith('/api/parcours/a%2Fb', { label: 'Libellé', definition, expectedVersion: 3 })
    await deleteParcours('a/b')
    expect(axios.delete).toHaveBeenLastCalledWith('/api/parcours/a%2Fb', undefined)
    await deleteParcours('a/b', null)
    expect(axios.delete).toHaveBeenLastCalledWith('/api/parcours/a%2Fb', undefined)
    await deleteParcours('a/b', 0)
    expect(axios.delete).toHaveBeenLastCalledWith('/api/parcours/a%2Fb', { params: { expectedVersion: 0 } })
  })

  it('compile et prévisualise', async () => {
    await compileParcours('a/b', true)
    expect(axios.post).toHaveBeenLastCalledWith('/api/parcours/a%2Fb/compile', { dryRun: true, replaceDraft: false })
    await compileParcours('a', false, true)
    expect(axios.post).toHaveBeenLastCalledWith('/api/parcours/a/compile', { dryRun: false, replaceDraft: true })
    await previewParcours('k', 'L', definition)
    expect(axios.post).toHaveBeenLastCalledWith('/api/parcours/preview', { key: 'k', label: 'L', definition })
  })
})

describe('notifications', () => {
  it('liste avec ses paramètres, compte les non lues', async () => {
    await listNotifications()
    expect(axios.get).toHaveBeenLastCalledWith('/api/notifications', { params: {} })
    await listNotifications({ page: 2, size: 5 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/notifications', { params: { page: 2, size: 5 } })
    vi.mocked(axios.get).mockResolvedValueOnce({ data: { count: 7 } })
    expect(await getUnreadCount()).toBe(7)
    expect(axios.get).toHaveBeenLastCalledWith('/api/notifications/unread-count')
  })

  it('marque lues', async () => {
    await markNotificationRead('n1')
    expect(axios.patch).toHaveBeenCalledWith('/api/notifications/n1/read')
    await markAllNotificationsRead()
    expect(axios.post).toHaveBeenCalledWith('/api/notifications/read-all')
  })
})

describe('assistant', () => {
  it('lit statut, conversations et actions', async () => {
    await getAssistantStatus()
    expect(axios.get).toHaveBeenLastCalledWith('/api/assistant/status')
    await listConversations()
    expect(axios.get).toHaveBeenLastCalledWith('/api/assistant/conversations')
    await getConversation('c1')
    expect(axios.get).toHaveBeenLastCalledWith('/api/assistant/conversations/c1')
    await listActions('c1')
    expect(axios.get).toHaveBeenLastCalledWith('/api/assistant/conversations/c1/actions')
  })

  it('envoie un message, applique, écarte et supprime', async () => {
    await sendAssistantMessage('salut')
    expect(axios.post).toHaveBeenLastCalledWith('/api/assistant/messages', { message: 'salut', conversationId: null })
    await sendAssistantMessage('salut', 'c1')
    expect(axios.post).toHaveBeenLastCalledWith('/api/assistant/messages', { message: 'salut', conversationId: 'c1' })
    await applyAction('c1', 'a1')
    expect(axios.post).toHaveBeenLastCalledWith('/api/assistant/conversations/c1/actions/a1/apply')
    await dismissAction('c1', 'a1')
    expect(axios.post).toHaveBeenLastCalledWith('/api/assistant/conversations/c1/actions/a1/dismiss')
    await deleteConversation('c1')
    expect(axios.delete).toHaveBeenCalledWith('/api/assistant/conversations/c1')
  })
})

describe('taskQuestionSchemas', () => {
  it('ne transmet que les paramètres de page renseignés', async () => {
    await listTaskQuestionSchemas()
    expect(axios.get).toHaveBeenLastCalledWith('/api/task-question-schemas', { params: {} })
    await listTaskQuestionSchemas({ page: 0, size: 0 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/task-question-schemas', { params: { page: 0, size: 0 } })
    await listTaskQuestionSchemas({ size: 4 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/task-question-schemas', { params: { size: 4 } })
  })

  it('crée, met à jour, supprime et lit le schéma d’une tâche', async () => {
    const create = { schemaKey: 'k', label: 'L', fieldDefinitions: [] }
    await createTaskQuestionSchema(create)
    expect(axios.post).toHaveBeenLastCalledWith('/api/task-question-schemas', create)
    await updateTaskQuestionSchema('k', { label: 'L2', fieldDefinitions: [] })
    expect(axios.put).toHaveBeenLastCalledWith('/api/task-question-schemas/k', { label: 'L2', fieldDefinitions: [] })
    await deleteTaskQuestionSchema('k')
    expect(axios.delete).toHaveBeenLastCalledWith('/api/task-question-schemas/k')
    await getTaskQuestionSchemaForTask('k', 't1')
    expect(axios.get).toHaveBeenLastCalledWith('/api/task-question-schemas/k/runtime', { params: { taskId: 't1' } })
  })
})

describe('types', () => {
  it('liste les types de relation', () => {
    expect(RELATION_TYPES).toEqual(['PARENT_CHILD', 'SUBSEQUENT', 'LINKED', 'DUPLICATE', 'MERGED_INTO'])
    expect(MANUAL_ELEMENT_TYPES).toEqual(['ATTACHMENT', 'INFORMATION', 'NOTE', 'LINK'])
    expect(DOSSIER_STATUSES).toEqual(['DRAFT', 'OUVERT', 'EN_COURS', 'SUSPENDU', 'CLOTURE', 'ARCHIVE'])
  })
})

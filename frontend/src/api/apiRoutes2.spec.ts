import { beforeEach, describe, expect, it, vi } from 'vitest'
import axios from 'axios'
import {
  activateDocumentTemplate,
  archiveDocumentTemplate,
  createConnector,
  createDocumentTemplate,
  deleteConnector,
  listConnectors,
  listDocumentTemplates,
  newDocumentTemplateVersion,
  updateConnector,
  updateDocumentTemplate,
} from './admin'
import {
  addDossierElement,
  createDossier,
  createDossierRelation,
  getDossierById,
  getDossierByRef,
  listDossierElements,
  listDossierRelations,
  listDossiers,
  listDossierWorkflows,
  startDossierWorkflow,
  updateDossierFields,
  updateDossierStatus,
} from './dossiers'
import {
  clearDeadline,
  clearReplyWorkflow,
  createDossierType,
  evaluateFieldRules,
  getDeadline,
  getDossierType,
  getReplyWorkflow,
  grantDossierTypeAcl,
  listAllDossierTypes,
  listDossierTypeDocumentTemplates,
  listDossierTypes,
  revokeDossierTypeAcl,
  setDeadline,
  setReplyWorkflow,
  updateDossierType,
} from './dossierTypes'
import { depositMail, listDepositPoints } from './mailDeposits'
import { classifyAttachment, downloadElementContent, elementContentUrl, uploadAttachment } from './elements'
import { validateExpression } from './expressions'
import { getSlaSettings, upsertSlaSettings } from './slaSettings'
import { listLinkIncidents, listTenantIncidents, retryIncident } from './incidents'

vi.mock('axios')

const formOf = (body: unknown) => Object.fromEntries((body as FormData).entries())

beforeEach(() => {
  vi.mocked(axios.get).mockReset().mockResolvedValue({ data: 'got', status: 200 })
  vi.mocked(axios.post).mockReset().mockResolvedValue({ data: 'posted' })
  vi.mocked(axios.put).mockReset().mockResolvedValue({ data: 'put' })
  vi.mocked(axios.patch).mockReset().mockResolvedValue({ data: 'patched' })
  vi.mocked(axios.delete).mockReset().mockResolvedValue({ data: 'deleted' })
})

describe('admin', () => {
  it('liste les gabarits avec leurs paramètres exacts', async () => {
    await listDocumentTemplates()
    expect(axios.get).toHaveBeenLastCalledWith('/api/document-templates', {
      params: { templateKey: undefined, includeContent: false, page: undefined, size: undefined },
    })
    await listDocumentTemplates('K', true, { page: 1, size: 5 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/document-templates', {
      params: { templateKey: 'K', includeContent: true, page: 1, size: 5 },
    })
  })

  it('crée, modifie, active, archive, versionne', async () => {
    const payload = { templateKey: 'k', label: 'l', htmlContent: '<p/>' }
    expect(await createDocumentTemplate(payload)).toBe('posted')
    expect(axios.post).toHaveBeenLastCalledWith('/api/document-templates', payload)
    expect(await updateDocumentTemplate('i1', { label: 'x' })).toBe('patched')
    expect(axios.patch).toHaveBeenLastCalledWith('/api/document-templates/i1', { label: 'x' })
    await activateDocumentTemplate('i1')
    expect(axios.post).toHaveBeenLastCalledWith('/api/document-templates/i1/activate')
    await archiveDocumentTemplate('i1')
    expect(axios.post).toHaveBeenLastCalledWith('/api/document-templates/i1/archive')
    await newDocumentTemplateVersion('i1')
    expect(vi.mocked(axios.post).mock.calls.at(-1)![0]).toMatch(/^\/api\/document-templates\/i1\/.+/)
  })

  it('connecteurs : liste paginée, création, modification, suppression', async () => {
    await listConnectors()
    expect(axios.get).toHaveBeenLastCalledWith('/api/connectors', { params: {} })
    await listConnectors({ page: 0, size: 0 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/connectors', { params: { page: 0, size: 0 } })
    await listConnectors({ page: 2 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/connectors', { params: { page: 2 } })
    await listConnectors({ size: 3 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/connectors', { params: { size: 3 } })
    await createConnector({ name: 'n', connectorType: 't' })
    expect(axios.post).toHaveBeenLastCalledWith('/api/connectors', { name: 'n', connectorType: 't' })
    await updateConnector('c1', { enabled: false })
    expect(axios.patch).toHaveBeenLastCalledWith('/api/connectors/c1', { enabled: false })
    await deleteConnector('c1')
    expect(axios.delete).toHaveBeenLastCalledWith('/api/connectors/c1')
  })
})

describe('dossiers', () => {
  it('construit la requête de liste sans champs vides', async () => {
    await listDossiers()
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers', { params: {} })
    await listDossiers({
      page: 0,
      size: 0,
      sort: 'ref,asc',
      status: 'OUVERT',
      dossierTypeCode: 'T',
      reference: 'R',
      fieldFilters: { nom: 'Dupont', vide: '', autre: 'x' },
    })
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers', {
      params: { page: 0, size: 0, sort: 'ref,asc', status: 'OUVERT', dossierTypeCode: 'T', reference: 'R', 'f.nom': 'Dupont', 'f.autre': 'x' },
    })
    await listDossiers({ sort: '', status: undefined, dossierTypeCode: '', reference: '' })
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers', { params: {} })
    await listDossiers({ page: 3 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers', { params: { page: 3 } })
    await listDossiers({ size: 9 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers', { params: { size: 9 } })
  })

  it('lit, crée et modifie', async () => {
    await getDossierById('d1')
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers/d1')
    await getDossierByRef('DOS-1')
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers', { params: { ref: 'DOS-1' } })
    const payload = { dossierTypeCode: 'T', label: 'L', fields: {} }
    await createDossier(payload)
    expect(axios.post).toHaveBeenLastCalledWith('/api/dossiers', payload)
    await updateDossierStatus('d1', 'OUVERT', 3)
    expect(axios.patch).toHaveBeenLastCalledWith('/api/dossiers/d1/status', { status: 'OUVERT', expectedVersion: 3 })
    await updateDossierFields('d1', { a: 1 }, 4)
    expect(axios.patch).toHaveBeenLastCalledWith('/api/dossiers/d1/fields', { fields: { a: 1 }, expectedVersion: 4 })
  })

  it('relations, éléments et workflows', async () => {
    await listDossierRelations('d1')
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers/d1/relations')
    await createDossierRelation('d1', { targetDossierId: 't', type: 'LINKED' })
    expect(axios.post).toHaveBeenLastCalledWith('/api/dossiers/d1/relations', { targetDossierId: 't', type: 'LINKED' })
    await listDossierElements('d1')
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers/d1/elements', { params: { page: undefined, size: undefined } })
    await listDossierElements('d1', { page: 1, size: 2 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers/d1/elements', { params: { page: 1, size: 2 } })
    const el = { type: 'NOTE' as const, label: 'l', metadata: {} }
    await addDossierElement('d1', el)
    expect(axios.post).toHaveBeenLastCalledWith('/api/dossiers/d1/elements', el)
    await listDossierWorkflows('d1')
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers/d1/workflows', { params: { page: undefined, size: undefined } })
    await listDossierWorkflows('d1', { page: 1, size: 2 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossiers/d1/workflows', { params: { page: 1, size: 2 } })
    await startDossierWorkflow('d1', 'proc', { v: 1 }, 'key')
    expect(axios.post).toHaveBeenLastCalledWith('/api/dossiers/d1/workflows', { processDefinitionKey: 'proc', variables: { v: 1 } }, { headers: { 'Idempotency-Key': 'key' } })
  })
})

describe('dossierTypes', () => {
  it('liste avec les seuls paramètres renseignés, et toutes les pages', async () => {
    await listDossierTypes()
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossier-types', { params: {} })
    await listDossierTypes({ page: 0, size: 0 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossier-types', { params: { page: 0, size: 0 } })
    await listDossierTypes({ page: 1 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossier-types', { params: { page: 1 } })
    await listDossierTypes({ size: 5 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossier-types', { params: { size: 5 } })

    vi.mocked(axios.get).mockReset()
    vi.mocked(axios.get)
      .mockResolvedValueOnce({ data: { content: [{ code: 'A' }], page: 0, size: 100, totalElements: 2, totalPages: 2 } })
      .mockResolvedValueOnce({ data: { content: [{ code: 'B' }], page: 1, size: 100, totalElements: 2, totalPages: 2 } })
    expect(await listAllDossierTypes()).toEqual([{ code: 'A' }, { code: 'B' }])
    expect(axios.get).toHaveBeenNthCalledWith(1, '/api/dossier-types', { params: { page: 0, size: 100 } })
    expect(axios.get).toHaveBeenNthCalledWith(2, '/api/dossier-types', { params: { page: 1, size: 100 } })
  })

  it('lit, crée, modifie, évalue les règles', async () => {
    expect(await getDossierType('T')).toBe('got')
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossier-types/T')
    const payload = { code: 'T', label: 'L', workflowKey: 'w' }
    await createDossierType(payload)
    expect(axios.post).toHaveBeenLastCalledWith('/api/dossier-types', payload)
    await updateDossierType('T', { label: 'L2' })
    expect(axios.patch).toHaveBeenLastCalledWith('/api/dossier-types/T', { label: 'L2' })
    await evaluateFieldRules('a/b', { x: 1 })
    expect(axios.post).toHaveBeenLastCalledWith('/api/dossier-types/a%2Fb/evaluate-rules', { fields: { x: 1 } })
    await listDossierTypeDocumentTemplates('T')
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossier-types/T/document-templates')
  })

  it('droits d’accès', async () => {
    await grantDossierTypeAcl('T', 'u1', 'EDIT')
    expect(axios.post).toHaveBeenLastCalledWith('/api/dossier-types/T/acl', { subjectUserId: 'u1', permission: 'EDIT' })
    await revokeDossierTypeAcl('T', 'u1')
    expect(axios.delete).toHaveBeenLastCalledWith('/api/dossier-types/T/acl/u1')
  })

  it.each([
    ['workflow de réponse', getReplyWorkflow, 'reply-workflow'],
    ['échéance', getDeadline, 'deadline'],
  ])('%s : null si 204 ou corps vide, sinon le corps', async (_n, getter, path) => {
    vi.mocked(axios.get).mockResolvedValueOnce({ data: '', status: 204 })
    expect(await getter('a/b')).toBeNull()
    expect(axios.get).toHaveBeenLastCalledWith(`/api/dossier-types/a%2Fb/${path}`)
    vi.mocked(axios.get).mockResolvedValueOnce({ data: { x: 1 }, status: 204 })
    expect(await getter('T')).toBeNull()
    vi.mocked(axios.get).mockResolvedValueOnce({ data: '', status: 200 })
    expect(await getter('T')).toBeNull()
    vi.mocked(axios.get).mockResolvedValueOnce({ data: { x: 1 }, status: 200 })
    expect(await getter('T')).toEqual({ x: 1 })
  })

  it('écrit et efface le workflow de réponse et l’échéance', async () => {
    const reply = { mode: 'SUR_DOSSIER' as const, workflowKey: 'w', childTypeCode: null }
    expect(await setReplyWorkflow('a/b', reply)).toBe('put')
    expect(axios.put).toHaveBeenLastCalledWith('/api/dossier-types/a%2Fb/reply-workflow', reply)
    await clearReplyWorkflow('a/b')
    expect(axios.delete).toHaveBeenLastCalledWith('/api/dossier-types/a%2Fb/reply-workflow')
    const deadline = { fieldName: 'f', reminderDays: 3, escalationGroup: null }
    expect(await setDeadline('a/b', deadline)).toBe('put')
    expect(axios.put).toHaveBeenLastCalledWith('/api/dossier-types/a%2Fb/deadline', deadline)
    await clearDeadline('a/b')
    expect(axios.delete).toHaveBeenLastCalledWith('/api/dossier-types/a%2Fb/deadline')
  })
})

describe('mailDeposits', () => {
  it('liste les points et dépose avec expéditeur et objet rognés, s’ils existent', async () => {
    await listDepositPoints()
    expect(axios.get).toHaveBeenLastCalledWith('/api/mail-deposit-points')
    vi.mocked(axios.post).mockResolvedValue({ data: { results: ['r'] } })
    const f = new File(['x'], 'a.eml')
    expect(await depositMail('p/1', [f, f], { expediteur: ' a@b ', objet: ' Sujet ' })).toEqual(['r'])
    let [url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect(url).toBe('/api/mail-deposit-points/p%2F1/deposits')
    expect((body as FormData).getAll('files')).toHaveLength(2)
    expect(formOf(body)).toMatchObject({ expediteur: 'a@b', objet: 'Sujet' })
    await depositMail('p', [f], { expediteur: '  ', objet: '' })
    ;[url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect([...(body as FormData).keys()]).toEqual(['files'])
    await depositMail('p', [f], {})
    ;[url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect([...(body as FormData).keys()]).toEqual(['files'])
    await depositMail('p', [f], { objet: 'seul' })
    ;[url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect(formOf(body)).toEqual({ files: expect.any(File), objet: 'seul' })
    await depositMail('p', [f], { expediteur: 'seul' })
    ;[url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect(formOf(body)).toEqual({ files: expect.any(File), expediteur: 'seul' })
  })
})

describe('elements', () => {
  it('téléverse en multipart avec libellé et clé de pièce éventuelle', async () => {
    const f = new File(['x'], 'a.pdf')
    await uploadAttachment('d1', f, 'Libellé', 'KEY')
    let [url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    const config = vi.mocked(axios.post).mock.calls.at(-1)![2]
    expect(url).toBe('/api/dossiers/d1/elements/attachment')
    expect(formOf(body)).toEqual({ file: expect.any(File), label: 'Libellé', pieceKey: 'KEY' })
    expect(config).toEqual({ headers: { 'Content-Type': 'multipart/form-data' } })
    await uploadAttachment('d1', f, 'L')
    ;[url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect(formOf(body)).toEqual({ file: expect.any(File), label: 'L' })
    await uploadAttachment('d1', f, 'L', null)
    ;[url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect(formOf(body)).toEqual({ file: expect.any(File), label: 'L' })
    await uploadAttachment('d1', f, 'L', '')
    ;[url, body] = vi.mocked(axios.post).mock.calls.at(-1)!
    expect(formOf(body)).toEqual({ file: expect.any(File), label: 'L' })
  })

  it('reclasse, donne l’URL du contenu et le télécharge', async () => {
    await classifyAttachment('d1', 'e1', 'P')
    expect(axios.put).toHaveBeenLastCalledWith('/api/dossiers/d1/elements/e1/piece-type', { pieceKey: 'P' })
    await classifyAttachment('d1', 'e1', null)
    expect(axios.put).toHaveBeenLastCalledWith('/api/dossiers/d1/elements/e1/piece-type', { pieceKey: null })
    expect(elementContentUrl('a/b')).toBe('/api/dossier-elements/a%2Fb/content')
    await downloadElementContent('a/b')
    expect(axios.get).toHaveBeenLastCalledWith('/api/dossier-elements/a%2Fb/content', { responseType: 'blob' })
  })
})

describe('expressions, SLA, incidents', () => {
  it('valide une expression', async () => {
    await validateExpression('a > 1')
    expect(axios.post).toHaveBeenLastCalledWith('/api/expressions/validate', { expression: 'a > 1' })
  })

  it('lit et écrit les réglages SLA', async () => {
    expect(await getSlaSettings()).toBe('got')
    expect(axios.get).toHaveBeenLastCalledWith('/api/tenant/sla-settings')
    const payload = {
      complianceTargetPercent: 95,
      alertingEnabled: true,
      alertIntervalMinutes: 15,
      alertEmails: [],
      webhookIds: [],
      biExportEnabled: false,
      biIntervalHours: 24,
      biRetentionDays: 30,
    }
    expect(await upsertSlaSettings(payload)).toBe('put')
    expect(axios.put).toHaveBeenLastCalledWith('/api/tenant/sla-settings', payload)
  })

  it('incidents : par lien, rejeu, par tenant', async () => {
    await listLinkIncidents('a/b')
    expect(axios.get).toHaveBeenLastCalledWith('/api/workflow-links/a%2Fb/incidents')
    await retryIncident('a/b', 'j/1')
    expect(axios.post).toHaveBeenLastCalledWith('/api/workflow-links/a%2Fb/incidents/j%2F1/retry')
    await listTenantIncidents()
    expect(axios.get).toHaveBeenLastCalledWith('/api/admin/incidents', { params: {} })
    await listTenantIncidents({ page: 2, size: 5 })
    expect(axios.get).toHaveBeenLastCalledWith('/api/admin/incidents', { params: { page: 2, size: 5 } })
  })
})

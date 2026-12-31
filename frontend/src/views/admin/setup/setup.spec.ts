import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { defineComponent, h } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'
import * as dossierTypes from '@/api/dossierTypes'
import * as drafts from '@/api/drafts'
import * as parcours from '@/api/parcours'
import * as schemas from '@/api/taskQuestionSchemas'
import * as userGroups from '@/api/userGroups'
import * as workflows from '@/api/workflows'
import * as resolver from '@/components/workflow/bpmn-blocks/valueSourceResolver'
import * as admin from '@/api/admin'
import * as notifications from '@/api/notificationTemplates'
import type { DossierType } from '@/api/types'
import { camelFrom, codeFrom, firstFree, slugFrom } from './keys'
import { freeProcessKey } from './processKey'
import SetupWizardView from './SetupWizardView.vue'

vi.mock('@/api/dossierTypes')
vi.mock('@/api/drafts')
vi.mock('@/api/parcours')
vi.mock('@/api/taskQuestionSchemas')
vi.mock('@/api/userGroups')
vi.mock('@/api/workflows')
vi.mock('@/api/admin')
vi.mock('@/api/expressions')
vi.mock('@/api/notificationTemplates')
vi.mock('@/api/documents')
/** dmn-js ne tourne pas sous jsdom : le faux canevas rend le XML reçu, ou celui qu'un test impose. */
const dmn = vi.hoisted(() => ({ xml: null as string | null, failed: false }))
vi.mock('@/components/workflow/DmnEditorCanvas.vue', () => ({
  default: defineComponent({
    props: { dmnXml: { type: String, required: true } },
    setup(props, { expose }) {
      // Par défaut, la table telle que l'administrateur la remplit : une entrée nommée et une règle.
      const filled = () => props.dmnXml.replace('<text></text>', '<text>montant</text>').replace('</decisionTable>', '<rule id="r1"/></decisionTable>')
      expose({ saveXML: async () => dmn.xml ?? filled(), addInput: async () => true })
      return () => h('div')
    },
  }),
}))
vi.mock('@/components/workflow/bpmn-blocks/valueSourceResolver')
vi.mock('bpmn-js/lib/NavigatedViewer', () => ({
  default: class {
    importXML = vi.fn().mockResolvedValue(undefined)
    destroy = vi.fn()
    get = () => ({ zoom: vi.fn(), addMarker: vi.fn() })
  },
}))

const conge: DossierType = {
  id: '1', tenantId: 't', code: 'CONGE', label: 'Congé', workflowKey: 'conge', active: false, allowUnknownFields: false,
  fieldDefinitions: [],
}
const rh = { code: 'RH', label: 'RH', idpGroup: null, members: [{ userId: 'u1', displayName: 'Ana' }], responsibles: [] }
const stored: parcours.ParcoursView = {
  key: 'conge', label: 'Congé', version: 3, updatedAt: 't', updatedBy: 'u',
  definition: {
    statuses: [], allowedDossierStatuses: ['OUVERT'], onStartDossierStatus: null, dossierTypeCode: 'CONGE',
    steps: [{ id: 'avis', kind: 'QUESTION', params: { schemaKey: 'avis', candidateGroups: 'RH' }, next: null, branches: [], defaultNext: null }],
  },
}
const compiled = { xml: '<new/>', sha256: 'a', warnings: [], draftWritten: true, replacedExistingDraft: false, draftUpdatedAt: '2026-12-23T10:00:00Z' }

async function open(path: string) {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/admin/setup/:code?', component: SetupWizardView },
      { path: '/:other(.*)', component: { template: '<i/>' } },
    ],
  })
  await router.push(path)
  const wrapper = mount({ template: '<router-view />' }, { global: { plugins: [router] } })
  await flushPromises()
  return { wrapper, router }
}

async function click(wrapper: Awaited<ReturnType<typeof open>>['wrapper'], testid: string) {
  await wrapper.get(`[data-testid="${testid}"]`).trigger('click')
  await flushPromises()
}

beforeEach(() => {
  vi.resetAllMocks()
  vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([])
  vi.mocked(dossierTypes.listDossierTypeGroupAccess).mockResolvedValue([])
  vi.mocked(dossierTypes.getDossierTypeReadiness).mockResolvedValue({ dossierTypeCode: 'CONGE', workflowKey: 'conge', ready: false, findings: [] })
  vi.mocked(drafts.listPendingDrafts).mockResolvedValue([])
  vi.mocked(parcours.listParcours).mockResolvedValue([])
  vi.mocked(parcours.previewParcours).mockResolvedValue({ ...compiled, draftWritten: false })
  vi.mocked(parcours.compileParcours).mockResolvedValue(compiled)
  vi.mocked(workflows.listAllWorkflowTypeConfigs).mockResolvedValue([])
  vi.mocked(workflows.getBpmnDeploymentInfo).mockResolvedValue(null)
  vi.mocked(workflows.getDeployedBpmnXml).mockResolvedValue(null)
  vi.mocked(userGroups.listUserGroups).mockResolvedValue([rh])
  vi.mocked(userGroups.listUserDirectory).mockResolvedValue([{ userId: 'u2', displayName: 'Bob', email: null }])
  vi.mocked(resolver.resolveValueSource).mockResolvedValue([{ value: 'RH', label: 'RH' }])
  vi.mocked(admin.listDocumentTemplates).mockResolvedValue({ content: [], page: 0, size: 100, totalElements: 0, totalPages: 0 })
  vi.mocked(schemas.listTaskQuestionSchemas).mockResolvedValue({ content: [], page: 0, size: 100, totalElements: 0, totalPages: 0 })
  vi.mocked(notifications.listNotificationTemplates).mockResolvedValue({ content: [], page: 0, size: 100, totalElements: 0, totalPages: 0 })
  vi.mocked(admin.listConnectorDefinitions).mockResolvedValue([])
  vi.mocked(admin.listConnectors).mockResolvedValue({ content: [], page: 0, size: 100, totalElements: 0, totalPages: 0 })
})

describe('§187 — clés proposées', () => {
  it('derives codes and keys from a label, accents removed', () => {
    expect(codeFrom('Demande de congé (été) !')).toBe('DEMANDE_DE_CONGE_ETE')
    expect(codeFrom('2026 x')).toBe('')
    expect(codeFrom('a'.repeat(39) + ' b')).toBe('A'.repeat(39))
    expect(camelFrom('DEMANDE_DE_CONGE')).toBe('demandeDeConge')
    expect(camelFrom('12 Avis')).toBe('avis')
    expect(firstFree('RH', ['rh', 'RH_2'], '_')).toBe('RH_3')
    expect(slugFrom('Accusé de réception (été) !')).toBe('accuse-de-reception-ete')
    expect(slugFrom('a'.repeat(89) + ' b')).toBe('a'.repeat(89))
  })

  it('never proposes a process key already used by a type, a parcours, a draft or a deployment', async () => {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge])
    vi.mocked(parcours.listParcours).mockResolvedValue([{ key: 'conge2', label: 'x', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(drafts.listPendingDrafts).mockResolvedValue([{ type: 'BPMN', key: 'conge3' } as drafts.PendingDraft])
    vi.mocked(workflows.getBpmnDeploymentInfo).mockImplementation(async (key) => (key === 'conge4' ? ({} as never) : null))
    await expect(freeProcessKey('CONGE')).resolves.toBe('conge5')
  })
})

describe('§187 — assistant de mise en service', () => {
  it('creates the type inactive, with a generated key, then moves to the people', async () => {
    vi.mocked(dossierTypes.createDossierType).mockResolvedValue(conge)
    const { wrapper, router } = await open('/admin/setup')
    await wrapper.get('[data-testid="setup-label"]').setValue('Congé')
    expect((wrapper.get('[data-testid="setup-code"]').element as HTMLInputElement).value).toBe('CONGE')
    await wrapper.get('[data-testid="setup-dossier"]').trigger('submit')
    await flushPromises()
    expect(dossierTypes.createDossierType).toHaveBeenCalledWith(
      expect.objectContaining({ code: 'CONGE', workflowKey: 'conge', active: false }))
    expect(router.currentRoute.value.path).toBe('/admin/setup/CONGE')
    expect(wrapper.find('[data-testid="setup-actors"]').exists()).toBe(true)
  })

  it('shows the refusal of the server and stays on the dossier', async () => {
    vi.mocked(dossierTypes.createDossierType).mockRejectedValue({ response: { data: { detail: 'code pris' } }, isAxiosError: true })
    const { wrapper } = await open('/admin/setup')
    await wrapper.get('[data-testid="setup-label"]').setValue('Congé')
    await wrapper.get('[data-testid="setup-dossier"]').trigger('submit')
    await flushPromises()
    expect(wrapper.find('[data-testid="setup-error"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="setup-actors"]').exists()).toBe(false)
  })

  it('says when the resumed type does not exist', async () => {
    const { wrapper } = await open('/admin/setup/ABSENT')
    expect(wrapper.get('[data-testid="setup-error"]').text()).toContain('ABSENT')
  })

  it('creates a group, gives it the right and only then allows to continue', async () => {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge])
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-actors')
    expect(wrapper.get('[data-testid="setup-next"]').attributes('disabled')).toBeDefined()
    vi.mocked(dossierTypes.listDossierTypeGroupAccess).mockResolvedValue([{ groupCode: 'RH', permission: 'EDIT' }])
    await wrapper.get('[data-testid="setup-group-label"]').setValue('RH')
    await wrapper.get('[data-testid="setup-group-create"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    expect(userGroups.createUserGroup).toHaveBeenCalledWith({ code: 'RH_2', label: 'RH', idpGroup: null })
    expect(dossierTypes.grantDossierTypeGroupAccess).toHaveBeenCalledWith('CONGE', 'RH_2', 'EDIT')
    await wrapper.get('[data-testid="setup-member"]').setValue('u2')
    await click(wrapper, 'setup-member-add')
    expect(userGroups.addUserGroupMember).toHaveBeenCalledWith('RH', 'u2')
    await click(wrapper, 'setup-next')
    expect(wrapper.find('[data-testid="setup-connections"]').exists()).toBe(true)
  })

  it('saves the steps under the key of the type, with its version, and warns about a task for nobody', async () => {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge])
    vi.mocked(parcours.getParcours).mockResolvedValue(stored)
    vi.mocked(parcours.saveParcours).mockResolvedValue({ ...stored, version: 4 })
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-steps')
    // Aucun groupe n'a le droit de traiter : la tâche confiée à RH est signalée.
    expect(wrapper.find('[data-testid="setup-unassigned"]').exists()).toBe(true)
    await wrapper.get('[data-testid="setup-next"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    expect(parcours.saveParcours).toHaveBeenCalledWith('conge', 'Congé', expect.objectContaining({ dossierTypeCode: 'CONGE' }), 3)
    expect(wrapper.find('[data-testid="setup-follow-up"]').exists()).toBe(true)
  })

  it('creates a task form on the spot and gives it to the step that waits for one', async () => {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge])
    vi.mocked(dossierTypes.listDossierTypeGroupAccess).mockResolvedValue([{ groupCode: 'RH', permission: 'EDIT' }])
    vi.mocked(parcours.getParcours).mockRejectedValue({ response: { status: 404, data: {} }, isAxiosError: true })
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-steps')
    await click(wrapper, 'step-add')
    await wrapper.get('[data-testid="setup-form-label"]').setValue('Avis du chef')
    await wrapper.get('[data-testid="setup-form-create"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    expect(schemas.createTaskQuestionSchema).toHaveBeenCalledWith(
      { schemaKey: 'avisDuChef', label: 'Avis du chef', fieldDefinitions: [] })
    vi.mocked(parcours.saveParcours).mockResolvedValue(stored)
    await wrapper.get('[data-testid="setup-next"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    const saved = vi.mocked(parcours.saveParcours).mock.calls[0][2]
    expect(saved.steps[0].params).toEqual({ schemaKey: 'avisDuChef', candidateGroups: 'RH' })
  })

  it('leaves alone a process that was not designed as a parcours', async () => {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge])
    vi.mocked(parcours.getParcours).mockRejectedValue({ response: { status: 404, data: {} }, isAxiosError: true })
    vi.mocked(workflows.getDeployedBpmnXml).mockResolvedValue('<old/>')
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-steps')
    expect(wrapper.find('[data-testid="setup-external"]').exists()).toBe(true)
    await click(wrapper, 'setup-next')
    await wrapper.get('[data-testid="setup-next"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    vi.mocked(dossierTypes.updateDossierType).mockResolvedValue({ ...conge, active: true })
    await click(wrapper, 'setup-go')
    expect(parcours.compileParcours).not.toHaveBeenCalled()
    expect(dossierTypes.updateDossierType).toHaveBeenCalledWith('CONGE', { active: true })
  })

  async function launchPage() {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge])
    vi.mocked(parcours.getParcours).mockResolvedValue(stored)
    const opened = await open('/admin/setup/CONGE')
    await click(opened.wrapper, 'setup-tab-launch')
    return opened.wrapper
  }

  it('publishes exactly the draft it wrote, then activates, and offers a test dossier', async () => {
    vi.mocked(dossierTypes.updateDossierType).mockResolvedValue({ ...conge, active: true })
    const wrapper = await launchPage()
    expect(wrapper.find('[data-testid="setup-replace"]').exists()).toBe(false)
    await click(wrapper, 'setup-go')
    expect(parcours.compileParcours).toHaveBeenCalledWith('conge', false, false)
    expect(drafts.publishDraft).toHaveBeenCalledWith('BPMN', 'conge', '2026-12-23T10:00:00Z')
    expect(dossierTypes.updateDossierType).toHaveBeenCalledWith('CONGE', { active: true })
    expect(wrapper.get('[data-testid="setup-try"]').attributes('href')).toBe('/dossiers/new?type=CONGE&trial=1')
  })

  it('keeps the type inactive while something else blocks', async () => {
    vi.mocked(dossierTypes.getDossierTypeReadiness).mockResolvedValue({
      dossierTypeCode: 'CONGE', workflowKey: 'conge', ready: false,
      findings: [
        { check: 'TYPE_INACTIVE', severity: 'BLOCKER', stepId: null, stepName: null, value: 'CONGE', source: null },
        { check: 'GROUP_EMPTY', severity: 'BLOCKER', stepId: 'avis', stepName: 'Avis', value: 'RH', source: 'userGroups' },
      ],
    })
    const wrapper = await launchPage()
    await click(wrapper, 'setup-go')
    expect(dossierTypes.updateDossierType).not.toHaveBeenCalled()
    expect(wrapper.find('[data-testid="setup-blocked"]').exists()).toBe(true)
    expect(wrapper.findAll('[data-testid="setup-findings"] li')).toHaveLength(1)
  })

  it('activates anyway when a template cites an unknown field, and shows the warning', async () => {
    // Avant activation, le bilan voit le type inactif ; après, il ne voit plus que l'avertissement.
    vi.mocked(dossierTypes.getDossierTypeReadiness).mockResolvedValueOnce({
      dossierTypeCode: 'CONGE', workflowKey: 'conge', ready: false,
      findings: [
        { check: 'TYPE_INACTIVE', severity: 'BLOCKER', stepId: null, stepName: null, value: 'CONGE', source: null },
        { check: 'TEMPLATE_UNKNOWN_FIELD', severity: 'WARNING', stepId: 'courrier', stepName: 'Courrier',
          value: 'accuse (dossierFields.motfi)', source: 'documentTemplates' },
      ],
    })
    vi.mocked(dossierTypes.getDossierTypeReadiness).mockResolvedValue({
      dossierTypeCode: 'CONGE', workflowKey: 'conge', ready: true,
      findings: [
        { check: 'TEMPLATE_UNKNOWN_FIELD', severity: 'WARNING', stepId: 'courrier', stepName: 'Courrier',
          value: 'accuse (dossierFields.motfi)', source: 'documentTemplates' },
      ],
    })
    vi.mocked(dossierTypes.updateDossierType).mockResolvedValue({ ...conge, active: true })
    const wrapper = await launchPage()
    await click(wrapper, 'setup-go')
    expect(dossierTypes.updateDossierType).toHaveBeenCalledWith('CONGE', { active: true })
    expect(wrapper.find('[data-testid="setup-done"]').exists()).toBe(true)
    const findings = wrapper.findAll('[data-testid="setup-findings"] li')
    expect(findings).toHaveLength(1)
    expect(findings[0].text()).toContain('Avertissement')
    expect(findings[0].text()).toContain('accuse (dossierFields.motfi)')
    expect(findings[0].text()).toContain('Courrier')
    expect(findings[0].get('a').attributes('href')).toBe('/admin/templates')
  })

  it('asks a confirmation before replacing a published process or a pending draft', async () => {
    vi.mocked(workflows.getDeployedBpmnXml).mockResolvedValue('<old/>')
    vi.mocked(drafts.listPendingDrafts).mockResolvedValue([{ type: 'BPMN', key: 'conge', author: 'agent' } as drafts.PendingDraft])
    vi.mocked(dossierTypes.updateDossierType).mockResolvedValue({ ...conge, active: true })
    const wrapper = await launchPage()
    expect(wrapper.get('[data-testid="setup-replace"]').text()).toContain('agent')
    expect(wrapper.get('[data-testid="setup-go"]').attributes('disabled')).toBeDefined()
    await wrapper.get('[data-testid="setup-confirm"]').setValue(true)
    await click(wrapper, 'setup-go')
    expect(parcours.compileParcours).toHaveBeenCalledWith('conge', false, true)
  })

  it('asks a confirmation when other types start the same process', async () => {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge, { ...conge, code: 'ABSENCE', label: 'Absence' }])
    vi.mocked(parcours.getParcours).mockResolvedValue(stored)
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-launch')
    expect(wrapper.get('[data-testid="setup-replace"]').text()).toContain('Absence')
    expect(wrapper.get('[data-testid="setup-go"]').attributes('disabled')).toBeDefined()
  })

  it('a refused publication leaves the type inactive and says why', async () => {
    vi.mocked(drafts.publishDraft).mockRejectedValue({ response: { status: 409, data: { detail: 'brouillon modifié' } }, isAxiosError: true })
    const wrapper = await launchPage()
    await click(wrapper, 'setup-go')
    expect(wrapper.get('[data-testid="setup-error"]').text()).toContain('brouillon modifié')
    expect(dossierTypes.updateDossierType).not.toHaveBeenCalled()
  })
})

const page = <T>(content: T[]) => ({ content, page: 0, size: 100, totalElements: content.length, totalPages: 1 })
const version = (status: string, n: number, extra = {}) => ({
  id: `${status}-${n}`, templateKey: 'accuse', variantKey: null, locale: null as string | null, label: 'Accusé', version: n, status, updatedAt: 't',
  updatedBy: 'bob', ...extra,
})
const withTemplates: parcours.ParcoursView = {
  ...stored,
  definition: {
    ...stored.definition,
    steps: [
      { id: 'courrier', kind: 'DOCUMENT', params: { documentType: 'accuse' }, next: null, branches: [], defaultNext: null },
      { id: 'mail', kind: 'NOTIFY', params: { notificationChannels: 'EMAIL', notificationTo: 'dossierField:email', notificationTemplate: 'avis' }, next: null, branches: [], defaultNext: null },
    ],
  },
}

async function launchWithTemplates(documents: object[], mails: object[], definition = withTemplates.definition) {
  vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge, { ...conge, code: 'ABSENCE', label: 'Absence', workflowKey: 'absence' }])
  vi.mocked(parcours.getParcours).mockResolvedValue({ ...withTemplates, definition })
  vi.mocked(dossierTypes.updateDossierType).mockResolvedValue({ ...conge, active: true })
  vi.mocked(admin.listDocumentTemplates).mockResolvedValue(page(documents) as never)
  vi.mocked(notifications.listNotificationTemplates).mockResolvedValue(page(mails) as never)
  const { wrapper } = await open('/admin/setup/CONGE')
  await click(wrapper, 'setup-tab-launch')
  return wrapper
}

describe('§188 — modèles à la mise en service', () => {
  it('activates new templates before publishing', async () => {
    const wrapper = await launchWithTemplates([version('DRAFT', 1)], [version('DRAFT', 1, { id: 'n1', templateKey: 'avis' })])
    expect(wrapper.findAll('[data-testid="setup-template"]')).toHaveLength(2)
    await click(wrapper, 'setup-go')
    expect(admin.activateDocumentTemplate).toHaveBeenCalledWith('DRAFT-1')
    expect(notifications.activateNotificationTemplate).toHaveBeenCalledWith('n1')
    expect(vi.mocked(admin.activateDocumentTemplate).mock.invocationCallOrder[0])
      .toBeLessThan(vi.mocked(parcours.compileParcours).mock.invocationCallOrder[0])
  })

  it('replaces a template in use only when ticked, and names the other types that use it', async () => {
    vi.mocked(workflows.getDeployedBpmnXml).mockImplementation(async (key) => (key === 'absence'
      ? '<definitions xmlns:flowable="http://flowable.org/bpmn"><serviceTask flowable:documentType="accuse"/></definitions>' : null))
    const wrapper = await launchWithTemplates([version('ACTIVE', 1), version('DRAFT', 2)], [version('ACTIVE', 1, { id: 'n0', templateKey: 'avis' })])
    const listed = wrapper.get('[data-testid="setup-template"]').text()
    expect(listed).toContain('Absence')
    expect(listed).toContain('bob')
    await click(wrapper, 'setup-go')
    expect(admin.activateDocumentTemplate).not.toHaveBeenCalled()
    await wrapper.get('[data-testid="setup-template-replace"]').setValue(true)
    await click(wrapper, 'setup-go')
    expect(admin.activateDocumentTemplate).toHaveBeenCalledWith('DRAFT-2')
  })

  it('ignores a draft older than the version in use', async () => {
    const wrapper = await launchWithTemplates([version('DRAFT', 1), version('ACTIVE', 2)], [])
    expect(wrapper.find('[data-testid="setup-templates"]').exists()).toBe(false)
  })

  it('never puts a withdrawn template back without a tick', async () => {
    const archived = await launchWithTemplates([version('DRAFT', 1), version('ARCHIVED', 2)], [])
    expect(archived.find('[data-testid="setup-templates"]').exists()).toBe(false)
    const newer = await launchWithTemplates([version('ARCHIVED', 1), version('DRAFT', 2)], [])
    expect(newer.find('[data-testid="setup-template-replace"]').exists()).toBe(true)
  })

  it('refuses to publish a step whose language no activated template covers', async () => {
    const wrapper = await launchWithTemplates([version('DRAFT', 1, { locale: 'fr' })], [version('DRAFT', 1, { id: 'n1', templateKey: 'avis' })])
    expect(wrapper.get('[data-testid="setup-unresolved"]').text()).toContain('accuse')
    expect(wrapper.get('[data-testid="setup-go"]').attributes('disabled')).toBeDefined()
    const frenchStep = { ...withTemplates.definition, steps: [{ ...withTemplates.definition.steps[0]!, params: { documentType: 'accuse', documentLocale: 'fr' } }] }
    const fine = await launchWithTemplates([version('DRAFT', 1, { locale: 'fr' })], [], frenchStep)
    expect(fine.find('[data-testid="setup-unresolved"]').exists()).toBe(false)
  })

  it('stops when a draft changed since it was shown', async () => {
    const wrapper = await launchWithTemplates([version('DRAFT', 1)], [version('DRAFT', 1, { id: 'n1', templateKey: 'avis' })])
    vi.mocked(admin.listDocumentTemplates).mockResolvedValue(page([version('DRAFT', 1, { updatedAt: 'later' })]) as never)
    await click(wrapper, 'setup-go')
    expect(wrapper.find('[data-testid="setup-error"]').exists()).toBe(true)
    expect(admin.activateDocumentTemplate).not.toHaveBeenCalled()
    expect(parcours.compileParcours).not.toHaveBeenCalled()
  })

  it('does not publish while the templates cannot be read', async () => {
    vi.mocked(admin.listDocumentTemplates).mockRejectedValue(new Error('down'))
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge])
    vi.mocked(parcours.getParcours).mockResolvedValue(withTemplates)
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-launch')
    expect(wrapper.get('[data-testid="setup-go"]').attributes('disabled')).toBeDefined()
  })

  it('does not publish when an activation is refused', async () => {
    vi.mocked(admin.activateDocumentTemplate).mockRejectedValue({ response: { status: 409, data: { detail: 'refusé' } }, isAxiosError: true })
    const wrapper = await launchWithTemplates([version('DRAFT', 1)], [version('ACTIVE', 1, { id: 'n0', templateKey: 'avis' })])
    await click(wrapper, 'setup-go')
    expect(wrapper.get('[data-testid="setup-error"]').text()).toContain('refusé')
    expect(parcours.compileParcours).not.toHaveBeenCalled()
  })
})

describe('§188 — création sur place et étape « Notifier »', () => {
  async function stepsPage() {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([{ ...conge, fieldDefinitions: [
      { name: 'email', label: 'E-mail', type: 'STRING', required: true },
    ] as never }])
    vi.mocked(parcours.getParcours).mockRejectedValue({ response: { status: 404, data: {} }, isAxiosError: true })
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-steps')
    await click(wrapper, 'step-add')
    await wrapper.get('[data-testid="step-kind"]').setValue('NOTIFY')
    return wrapper
  }

  it('offers the recipient and drafts, and a template excludes subject and body', async () => {
    vi.mocked(notifications.listNotificationTemplates).mockResolvedValue(page([version('DRAFT', 1, { templateKey: 'avis', label: 'Avis' })]) as never)
    vi.mocked(parcours.saveParcours).mockResolvedValue(stored)
    const wrapper = await stepsPage()
    await wrapper.get('[data-testid="param-notificationSubject"]').setValue('x')
    await wrapper.get('[data-testid="param-notificationTo"]').setValue('dossierField:email')
    expect(wrapper.find('[data-testid="recipient-warning"]').exists()).toBe(true)
    await wrapper.get('[data-testid="param-notificationTemplate"]').setValue('avis')
    expect(wrapper.find('[data-testid="param-notificationSubject"]').exists()).toBe(false)
    await wrapper.get('[data-testid="setup-next"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    expect(vi.mocked(parcours.saveParcours).mock.calls[0][2].steps[0].params).toEqual(
      { notificationChannels: 'EMAIL', notificationTo: 'dossierField:email', notificationTemplate: 'avis' })
  })

  it('creates an e-mail template from the steps, with a free key, and gives it to the step', async () => {
    vi.mocked(notifications.listNotificationTemplates).mockResolvedValue(page([version('ACTIVE', 1, { templateKey: 'avis-rendu' })]) as never)
    vi.mocked(parcours.saveParcours).mockResolvedValue(stored)
    const wrapper = await stepsPage()
    const details = wrapper.get('[data-testid="setup-new-notification"]')
    ;(details.element as HTMLDetailsElement).open = true
    await details.trigger('toggle')
    await flushPromises()
    await wrapper.get('[data-testid="setup-notification-label"]').setValue('Avis rendu')
    await wrapper.get('[data-testid="setup-notification-subject"]').setValue('Objet')
    await wrapper.get('[data-testid="setup-notification-text"]').setValue('Corps')
    await wrapper.get('[data-testid="setup-notification-create"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    expect(notifications.createNotificationTemplate).toHaveBeenCalledWith(expect.objectContaining(
      { templateKey: 'avis-rendu-2', label: 'Avis rendu', subject: 'Objet', textBody: 'Corps', htmlBody: null }))
    await wrapper.get('[data-testid="setup-next"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    expect(vi.mocked(parcours.saveParcours).mock.calls[0][2].steps[0].params.notificationTemplate).toBe('avis-rendu-2')
  })

  it('carries the language and variant of a created template to the step', async () => {
    vi.mocked(parcours.saveParcours).mockResolvedValue(stored)
    const wrapper = await stepsPage()
    const details = wrapper.get('[data-testid="setup-new-notification"]')
    ;(details.element as HTMLDetailsElement).open = true
    await details.trigger('toggle')
    await flushPromises()
    await wrapper.get('[data-testid="setup-notification-label"]').setValue('Avis')
    await wrapper.get('[data-testid="setup-notification-locale"]').setValue('fr')
    await wrapper.get('[data-testid="setup-notification-variant"]').setValue('court')
    await wrapper.get('[data-testid="setup-notification-subject"]').setValue('Objet')
    await wrapper.get('[data-testid="setup-notification-text"]').setValue('Corps')
    await wrapper.get('[data-testid="setup-notification-create"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    await wrapper.get('[data-testid="setup-next"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    expect(vi.mocked(parcours.saveParcours).mock.calls[0][2].steps[0].params).toEqual(expect.objectContaining(
      { notificationTemplate: 'avis', notificationLocale: 'fr', notificationVariant: 'court' }))
  })

  it('previews with sample values of the fields, and creates a document template from its own tab', async () => {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([{ ...conge, fieldDefinitions: [
      { name: 'motif', label: 'Motif', type: 'STRING', required: true },
      { name: 'secret', label: 'Secret', type: 'STRING', required: true, sensitive: true },
    ] as never }])
    vi.mocked(notifications.previewNotificationTemplate).mockResolvedValue({ subject: 'Rendu', textBody: 'T', htmlBody: null })
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-notifications')
    await click(wrapper, 'setup-notification-preview')
    expect(wrapper.get('[data-testid="setup-notification-rendered"]').text()).toContain('Rendu')
    const model = vi.mocked(notifications.previewNotificationTemplate).mock.calls[0][0].model as { dossier: { fields: object } }
    expect(model.dossier.fields).toEqual({ motif: 'Motif' })
    await click(wrapper, 'setup-tab-documents')
    await wrapper.get('[data-testid="setup-document-label"]').setValue('Accusé de réception')
    await wrapper.get('[data-testid="setup-document-create"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    expect(admin.createDocumentTemplate).toHaveBeenCalledWith(
      expect.objectContaining({ templateKey: 'accuse-de-reception', label: 'Accusé de réception', locale: undefined }))
  })
})

const definitions = [{
  type: 'http-rest', label: 'HTTP',
  configSchema: [
    { name: 'baseUrl', label: 'URL', type: 'URL' as const, required: true },
    { name: 'authHeaderValue', label: 'Secret', type: 'PASSWORD' as const, required: false },
    { name: 'mapping', label: 'Mapping', type: 'JSON' as const, required: false },
  ],
}]
const instance = { id: 'c1', tenantId: 't', name: 'COMPTA', connectorType: 'http-rest', enabled: true, config: {}, secretConfigured: { authHeaderValue: true } }

async function submit(wrapper: Awaited<ReturnType<typeof open>>['wrapper'], testid: string) {
  await wrapper.get(`[data-testid="${testid}"]`).element.closest('form')!.dispatchEvent(new Event('submit'))
  await flushPromises()
}

async function openDetails(wrapper: Awaited<ReturnType<typeof open>>['wrapper'], testid: string) {
  const details = wrapper.get(`[data-testid="${testid}"]`)
  ;(details.element as HTMLDetailsElement).open = true
  await details.trigger('toggle')
  await flushPromises()
}

async function emptySteps(kind: string) {
  vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge])
  vi.mocked(parcours.getParcours).mockRejectedValue({ response: { status: 404, data: {} }, isAxiosError: true })
  vi.mocked(parcours.saveParcours).mockResolvedValue(stored)
  const { wrapper } = await open('/admin/setup/CONGE')
  await click(wrapper, 'setup-tab-steps')
  await click(wrapper, 'step-add')
  await wrapper.get('[data-testid="step-kind"]').setValue(kind)
  return wrapper
}

describe('§189 — connexions', () => {
  beforeEach(() => {
    vi.mocked(admin.listConnectorDefinitions).mockResolvedValue(definitions)
    vi.mocked(admin.listConnectors).mockResolvedValue(page([instance]) as never)
    vi.mocked(admin.createConnector).mockResolvedValue({ ...instance, id: 'c2', name: 'ERP' } as never)
  })

  async function connections() {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge])
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-connections')
    return wrapper
  }

  it('creates a connection and forgets the secret, which is never shown again', async () => {
    const wrapper = await connections()
    const secret = () => wrapper.get('[data-testid="connector-config-field-authHeaderValue"]')
    expect(secret().attributes('type')).toBe('password')
    await wrapper.get('[data-testid="setup-connection-name"]').setValue(' ERP ')
    await wrapper.get('[data-testid="connector-config-field-baseUrl"]').setValue('https://erp.example.org')
    await secret().setValue('s3cr3t')
    await submit(wrapper, 'setup-connection-create')
    expect(admin.createConnector).toHaveBeenCalledWith({
      name: 'ERP', connectorType: 'http-rest', config: { baseUrl: 'https://erp.example.org', authHeaderValue: 's3cr3t' },
    })
    expect((secret().element as HTMLInputElement).value).toBe('')
    expect(wrapper.html()).not.toContain('s3cr3t')
  })

  it('sends JSON fields as objects and blocks invalid JSON before calling the API (#326)', async () => {
    const wrapper = await connections()
    await wrapper.get('[data-testid="setup-connection-name"]').setValue('ERP')
    await wrapper.get('[data-testid="connector-config-field-baseUrl"]').setValue('https://erp.example.org')
    const mapping = wrapper.get('[data-testid="connector-config-field-mapping"]')
    await mapping.setValue('{"fields":')
    await submit(wrapper, 'setup-connection-create')
    expect(wrapper.get('[data-testid="connector-config-error-mapping"]').exists()).toBe(true)
    expect(admin.createConnector).not.toHaveBeenCalled()

    await mapping.setValue('{"fields":{"code":"$.code"}}')
    await submit(wrapper, 'setup-connection-create')
    expect(admin.createConnector).toHaveBeenCalledWith({
      name: 'ERP',
      connectorType: 'http-rest',
      config: { baseUrl: 'https://erp.example.org', mapping: { fields: { code: '$.code' } } },
    })
  })

  it('says why a connection is refused and keeps the input', async () => {
    vi.mocked(admin.createConnector).mockRejectedValue({ response: { status: 400, data: { detail: 'URL refusée' } }, isAxiosError: true })
    const wrapper = await connections()
    await wrapper.get('[data-testid="setup-connection-name"]').setValue('ERP')
    await submit(wrapper, 'setup-connection-create')
    expect(wrapper.get('[data-testid="setup-error"]').text()).toContain('URL refusée')
    expect((wrapper.get('[data-testid="setup-connection-name"]').element as HTMLInputElement).value).toBe('ERP')
  })

  it('gives a connection created from the steps to the step that waits for one', async () => {
    const wrapper = await emptySteps('CONNECTOR')
    await openDetails(wrapper, 'setup-new-connection')
    await wrapper.get('[data-testid="setup-connection-name"]').setValue('ERP')
    vi.mocked(resolver.resolveValueSource).mockResolvedValue([{ value: 'c2', label: 'ERP' }])
    await submit(wrapper, 'setup-connection-create')
    await submit(wrapper, 'setup-next')
    expect(vi.mocked(parcours.saveParcours).mock.calls[0][2].steps[0].params).toEqual({ connectorInstanceId: 'c2' })
  })
})

describe('§189 — tables de décision', () => {
  beforeEach(() => {
    vi.mocked(workflows.getDeployedDmnXml).mockImplementation(async (key) => (key === 'bareme' ? '<old/>' : null))
    vi.mocked(workflows.getDmnDraft).mockImplementation(async (key) => (key === 'bareme2' ? ({ decisionKey: key } as never) : null))
    vi.mocked(workflows.saveDmnDraft).mockImplementation(async (key, xml) => ({ decisionKey: key, xml, updatedAt: 'now', updatedBy: 'u' }))
    dmn.xml = null
    dmn.failed = false
  })

  async function decision() {
    const wrapper = await emptySteps('DMN')
    await openDetails(wrapper, 'setup-new-decision')
    await wrapper.get('[data-testid="setup-decision-label"]').setValue('Barème')
    await submit(wrapper, 'setup-decision-start')
    return wrapper
  }

  it('publishes a new table under a free key and gives it to the step', async () => {
    const wrapper = await decision()
    vi.mocked(resolver.resolveValueSource).mockResolvedValue([{ value: 'bareme3', label: 'bareme3' }])
    await click(wrapper, 'setup-decision-publish')
    expect(workflows.saveDmnDraft).toHaveBeenCalledWith('bareme3', expect.stringContaining('id="bareme3"'))
    expect(drafts.publishDraft).toHaveBeenCalledWith('DMN', 'bareme3', 'now')
    await submit(wrapper, 'setup-next')
    expect(vi.mocked(parcours.saveParcours).mock.calls[0][2].steps[0].params).toEqual({ decisionTableReferenceKey: 'bareme3' })
  })

  it.each([
    ['another key', '<definitions><decision id="bareme"/></definitions>'],
    ['a second decision', '<definitions><decision id="bareme3"/><decision id="bareme"/></definitions>'],
    ['no XML', 'x'],
  ])('refuses a file with %s: it could replace a table in use', async (_case, xml) => {
    const wrapper = await decision()
    dmn.xml = xml
    await click(wrapper, 'setup-decision-publish')
    expect(wrapper.find('[data-testid="setup-error"]').exists()).toBe(true)
    expect(workflows.saveDmnDraft).not.toHaveBeenCalled()
  })

  it('does not publish a table that would decide nothing', async () => {
    const wrapper = await decision()
    dmn.xml = '<definitions><decision id="bareme3"><decisionTable><input><inputExpression><text/></inputExpression></input></decisionTable></decision></definitions>'
    await click(wrapper, 'setup-decision-publish')
    expect(wrapper.find('[data-testid="setup-error"]').exists()).toBe(true)
    expect(workflows.saveDmnDraft).not.toHaveBeenCalled()
  })

  it('does not replace a table published meanwhile, and keeps the input under another key', async () => {
    const wrapper = await decision()
    vi.mocked(workflows.getDeployedDmnXml).mockImplementation(async (key) => (key === 'bareme4' ? null : '<other/>'))
    vi.mocked(workflows.getDmnDraft).mockResolvedValue(null)
    await click(wrapper, 'setup-decision-publish')
    expect(wrapper.find('[data-testid="setup-error"]').exists()).toBe(true)
    expect(drafts.publishDraft).not.toHaveBeenCalled()
    await click(wrapper, 'setup-decision-publish')
    expect(drafts.publishDraft).toHaveBeenCalledWith('DMN', 'bareme4', 'now')
  })

  it('does not overwrite the draft someone else saved under the same key', async () => {
    const wrapper = await decision()
    vi.mocked(workflows.getDmnDraft).mockImplementation(async (key) => (key === 'bareme3' ? ({ decisionKey: key, updatedAt: 'theirs' } as never) : null))
    await click(wrapper, 'setup-decision-publish')
    expect(workflows.saveDmnDraft).not.toHaveBeenCalled()
    expect(wrapper.find('[data-testid="setup-error"]').exists()).toBe(true)
  })

  it('refuses a decision service, which could hide a table in use', async () => {
    const wrapper = await decision()
    dmn.xml = '<definitions><decision id="bareme3"/><decisionService id="bareme"/></definitions>'
    await click(wrapper, 'setup-decision-publish')
    expect(workflows.saveDmnDraft).not.toHaveBeenCalled()
  })
})

describe('§189 — suivi', () => {
  const dated: DossierType = {
    ...conge, retentionDays: null, retentionNever: false, slaTargetHours: 48,
    fieldDefinitions: [{ name: 'echeance', label: 'Échéance', type: 'DATE', required: false }] as never,
  }

  async function followUp(type = dated) {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([type])
    vi.mocked(dossierTypes.getDeadline).mockResolvedValue(null)
    vi.mocked(userGroups.listUserGroupOptions).mockResolvedValue([])
    vi.mocked(dossierTypes.updateDossierType).mockResolvedValue(type)
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-followUp')
    return wrapper
  }

  it('writes nothing when nothing changed', async () => {
    const wrapper = await followUp()
    await submit(wrapper, 'setup-next')
    expect(dossierTypes.updateDossierType).not.toHaveBeenCalled()
    expect(wrapper.find('[data-testid="setup-launch"]').exists()).toBe(true)
  })

  it('removes the SLA target without touching the retention', async () => {
    const wrapper = await followUp()
    await wrapper.get('[data-testid="setup-sla"]').setValue('')
    await submit(wrapper, 'setup-next')
    expect(dossierTypes.updateDossierType).toHaveBeenCalledWith('CONGE', { clearSlaTargetHours: true })
  })

  it('asks a confirmation before setting a retention that erases dossiers', async () => {
    const wrapper = await followUp()
    await wrapper.get('[data-testid="setup-retention-mode"]').setValue('days')
    await wrapper.get('[data-testid="setup-retention-days"]').setValue('30')
    expect(wrapper.get('[data-testid="setup-next"]').attributes('disabled')).toBeDefined()
    await wrapper.get('[data-testid="setup-retention-confirm"]').setValue(true)
    // Une autre durée demande une nouvelle confirmation.
    await wrapper.get('[data-testid="setup-retention-days"]').setValue('1')
    expect(wrapper.get('[data-testid="setup-next"]').attributes('disabled')).toBeDefined()
    await wrapper.get('[data-testid="setup-retention-days"]').setValue('30')
    await wrapper.get('[data-testid="setup-retention-confirm"]').setValue(true)
    await submit(wrapper, 'setup-next')
    expect(dossierTypes.updateDossierType).toHaveBeenCalledWith('CONGE', { retentionDays: 30, retentionNever: false })
  })

  it('does not leave the step with a deadline typed but not saved', async () => {
    const wrapper = await followUp()
    await wrapper.get('[data-testid="deadline-field"]').setValue('echeance')
    await submit(wrapper, 'setup-next')
    expect(wrapper.find('[data-testid="setup-error"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="setup-launch"]').exists()).toBe(false)
    await click(wrapper, 'deadline-save')
    await submit(wrapper, 'setup-next')
    expect(wrapper.find('[data-testid="setup-launch"]').exists()).toBe(true)
  })
})

describe('§191 — corrections après l’essai réel', () => {
  const inbound = {
    type: 'imap', label: 'IMAP', capabilities: [],
    configSchema: ['processKey', 'dossierTypeCode'].map((name) => ({ name, label: name, type: 'STRING' as const, required: true })),
  }
  const value = (wrapper: Awaited<ReturnType<typeof open>>['wrapper'], id: string) => (wrapper.get(`[data-testid="${id}"]`).element as HTMLInputElement).value

  beforeEach(() => {
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([conge])
    vi.mocked(dossierTypes.listDossierTypeGroupAccess).mockResolvedValue([{ groupCode: 'RH', permission: 'EDIT' }])
  })

  it('prefills the process key and the type of an inbound connection, also after a creation', async () => {
    vi.mocked(admin.listConnectorDefinitions).mockResolvedValue([inbound])
    vi.mocked(admin.createConnector).mockResolvedValue({ id: 'c1', name: 'Boîte' } as never)
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-connections')
    expect(value(wrapper, 'connector-config-field-processKey')).toBe('conge')
    expect(value(wrapper, 'connector-config-field-dossierTypeCode')).toBe('CONGE')
    expect(wrapper.find('[data-testid="setup-connection-inactive"]').exists()).toBe(true)
    await wrapper.get('[data-testid="setup-connection-name"]').setValue('Boîte')
    await wrapper.get('[data-testid="setup-connection-create"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    expect(admin.createConnector).toHaveBeenCalledWith(expect.objectContaining({ config: { processKey: 'conge', dossierTypeCode: 'CONGE' } }))
    expect(value(wrapper, 'connector-config-field-processKey')).toBe('conge')
  })

  it('keeps unsaved steps across tabs and refuses to launch without them', async () => {
    vi.mocked(parcours.getParcours).mockResolvedValue(stored)
    vi.mocked(parcours.saveParcours).mockResolvedValue({ ...stored, version: 4 })
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-steps')
    await click(wrapper, 'step-add')
    const steps = () => wrapper.findAll('[data-testid="step-remove"]').length
    expect(steps()).toBe(2)
    await click(wrapper, 'setup-tab-launch')
    expect(wrapper.find('[data-testid="setup-unsaved"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="setup-go"]').attributes('disabled')).toBeDefined()
    await click(wrapper, 'setup-tab-steps')
    expect(steps()).toBe(2)
    await wrapper.get('[data-testid="setup-next"]').element.closest('form')!.dispatchEvent(new Event('submit'))
    await flushPromises()
    await click(wrapper, 'setup-tab-launch')
    expect(wrapper.find('[data-testid="setup-unsaved"]').exists()).toBe(false)
  })

  it('asks before leaving the wizard with unsaved steps', async () => {
    vi.mocked(parcours.getParcours).mockResolvedValue(stored)
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false)
    const { wrapper, router } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-steps')
    await router.push('/admin/connectors')
    expect(confirm).not.toHaveBeenCalled()
    await router.push('/admin/setup/CONGE')
    await flushPromises()
    await click(wrapper, 'setup-tab-steps')
    await click(wrapper, 'step-add')
    await router.push('/admin/connectors')
    expect(confirm).toHaveBeenCalled()
    expect(router.currentRoute.value.path).toBe('/admin/setup/CONGE')
    confirm.mockRestore()
  })

  it('keeps a half-written e-mail template across tabs', async () => {
    const { wrapper } = await open('/admin/setup/CONGE')
    await click(wrapper, 'setup-tab-notifications')
    await wrapper.get('[data-testid="setup-notification-subject"]').setValue('Bonjour')
    await click(wrapper, 'setup-tab-actors')
    await click(wrapper, 'setup-tab-notifications')
    expect(value(wrapper, 'setup-notification-subject')).toBe('Bonjour')
  })
})

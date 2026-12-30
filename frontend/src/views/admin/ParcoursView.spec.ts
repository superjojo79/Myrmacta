import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ParcoursView from './ParcoursView.vue'
import ParcoursStepsEditor from '@/components/parcours/ParcoursStepsEditor.vue'
import * as api from '@/api/parcours'
import * as workflows from '@/api/workflows'
import * as resolver from '@/components/workflow/bpmn-blocks/valueSourceResolver'
import * as dossierTypes from '@/api/dossierTypes'
import * as schemas from '@/api/taskQuestionSchemas'
import * as expressions from '@/api/expressions'
import type { DossierType } from '@/api/types'
import * as admin from '@/api/admin'

vi.mock('@/api/parcours')
vi.mock('@/api/workflows')
vi.mock('@/components/workflow/bpmn-blocks/valueSourceResolver')
vi.mock('@/api/dossierTypes')
vi.mock('@/api/taskQuestionSchemas')
vi.mock('@/api/expressions')
vi.mock('@/api/admin')
const importXML = vi.hoisted(() => vi.fn())
vi.mock('bpmn-js/lib/NavigatedViewer', () => ({
  default: class {
    importXML = importXML
    destroy = vi.fn()
    get = () => ({ zoom: vi.fn(), addMarker: vi.fn() })
  },
}))

const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/admin/drafts', component: { template: '<i/>' } }] })
const mountView = () => mount(ParcoursView, { global: { plugins: [router] } })

const definition: api.ParcoursDefinition = {
  statuses: [{ code: 'OUVERT', label: 'Ouvert', initial: true, outcome: 'NONE' }, { code: 'FIN', label: 'Fin', initial: false, outcome: 'COMPLETED' }],
  allowedDossierStatuses: ['OUVERT'],
  onStartDossierStatus: null,
  steps: [{ id: 'saisie', kind: 'QUESTION', params: { schemaKey: 'avis' }, next: null, branches: [], defaultNext: null }],
}

const permis: DossierType = {
  id: '1', tenantId: 't', code: 'PERMIS', label: 'Permis riverain', workflowKey: 'permisRiverain', active: true, allowUnknownFields: false,
  fieldDefinitions: [
    { name: 'adresse', label: 'Adresse', type: 'STRING', required: true },
    { name: 'montant', label: 'Montant', type: 'NUMBER', required: false },
    { name: 'iban', label: 'IBAN', type: 'STRING', required: false, sensitive: true },
    { name: 'total', label: 'Total', type: 'NUMBER', required: false, formula: 'dossier.fields.montant * 2' },
  ],
}

describe('ParcoursView (LC5)', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(api.listParcours).mockResolvedValue([])
    vi.mocked(resolver.resolveValueSource).mockResolvedValue([{ value: 'avis', label: 'Avis' }])
    vi.mocked(dossierTypes.listAllDossierTypes).mockResolvedValue([permis])
    vi.mocked(schemas.listTaskQuestionSchemas).mockResolvedValue({
      content: [{ id: 's', schemaKey: 'avis', label: 'Avis', createdBy: 'u', updatedBy: 'u',
        fieldDefinitions: [{ name: 'decision', label: 'Décision', type: 'STRING', required: true }] }],
      page: 0, size: 100, totalElements: 1, totalPages: 1,
    })
    vi.mocked(expressions.validateExpression).mockResolvedValue({ valid: true })
    importXML.mockResolvedValue(undefined)
  })

  it('§181 : propose la langue et la variante du modèle choisi, et les champs du type comme destinataire', async () => {
    const template = (templateKey: string, locale: string | null, variantKey: string | null, status = 'ACTIVE') =>
      ({ templateKey, locale, variantKey, status }) as never
    vi.mocked(admin.listDocumentTemplates).mockResolvedValue({
      content: [template('courrier', 'nl', null), template('courrier', 'fr', 'court'), template('courrier', 'de', null, 'DRAFT'), template('autre', 'en', null)],
      page: 0, size: 100, totalElements: 4, totalPages: 1,
    })
    const steps: api.ParcoursStep[] = [
      { id: 'doc', kind: 'DOCUMENT', params: { documentType: 'courrier' }, next: null, branches: [], defaultNext: null },
      { id: 'tiers', kind: 'EXTERNAL', params: { schemaKey: 'avis' }, next: null, branches: [], defaultNext: null },
    ]
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 2, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({
      key: 'p', label: 'P', version: 1, definition: { ...definition, dossierTypeCode: 'PERMIS', steps }, updatedAt: 't', updatedBy: 'u',
    })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()

    const values = (testid: string) => wrapper.get(`select[data-testid="${testid}"]`).findAll('option').map((o) => o.element.value)
    expect(values('param-documentLocale')).toEqual(['', 'fr', 'nl', '__custom__'])
    expect(values('param-documentVariant')).toEqual(['', 'court', '__custom__'])
    expect(values('param-portalRecipient')).toContain('dossierField:adresse')
    expect(values('param-portalRecipient')).toContain('variable:decision')
    expect(values('param-portalRecipient')).not.toContain('dossierField:lignes')
  })

  it('offers the outputs of the chosen decision table to the branches', async () => {
    vi.mocked(workflows.getDeployedDmnXml).mockResolvedValue(
      '<definitions><decision><decisionTable hitPolicy="FIRST"><output name="serviceCible"/></decisionTable></decision></definitions>',
    )
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({
      key: 'p', label: 'P', version: 1, updatedAt: 't', updatedBy: 'u',
      definition: { ...definition, steps: [{ id: 'tri', kind: 'DMN', params: { decisionTableReferenceKey: 'routage' }, next: null, branches: [], defaultNext: null }] },
    })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()

    expect(workflows.getDeployedDmnXml).toHaveBeenCalledWith('routage')
    expect(wrapper.findAll('#parcours-variables option').map((o) => o.attributes('value'))).toContain('serviceCible')
  })

  it('lists the parcours and opens one for editing', async () => {
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'sinistre', label: 'Sinistre', version: 2, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({ key: 'sinistre', label: 'Sinistre', version: 2, definition, updatedAt: 't', updatedBy: 'u' })
    const wrapper = mountView()
    await flushPromises()
    expect(wrapper.findAll('[data-testid="parcours-row"]')).toHaveLength(1)
    await wrapper.get('[data-testid="parcours-open-sinistre"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="parcours-editor"]').exists()).toBe(true)
    expect(wrapper.findAll('[data-testid="parcours-step"]')).toHaveLength(1)
    expect((wrapper.get('[data-testid="parcours-key"]').element as HTMLInputElement).disabled).toBe(true)
  })

  it('creates a parcours with a step and saves it without a version', async () => {
    vi.mocked(api.saveParcours).mockResolvedValue({ key: 'p1', label: 'P', version: 1, definition, updatedAt: 't', updatedBy: 'u' })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-new"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="parcours-key"]').setValue('p1')
    await wrapper.get('[data-testid="parcours-label"]').setValue('P')
    await wrapper.get('[data-testid="step-add"]').trigger('click')
    await wrapper.get('[data-testid="param-schemaKey"]').setValue('avis')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const call = vi.mocked(api.saveParcours).mock.calls[0]
    expect(call[0]).toBe('p1')
    expect(call[2].steps[0].params).toEqual({ schemaKey: 'avis' })
    expect(call[3]).toBeNull()
    expect(wrapper.get('[data-testid="parcours-notice"]').text()).toContain('version 1')
  })

  it('refuses to compile an unsaved parcours and shows the server message when saving fails', async () => {
    vi.mocked(api.saveParcours).mockRejectedValue({ response: { status: 400, data: { detail: 'step a: unknown next nowhere' } } })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-new"]').trigger('click')
    await wrapper.get('[data-testid="parcours-key"]').setValue('p1')
    await wrapper.get('[data-testid="parcours-label"]').setValue('P')
    expect((wrapper.get('[data-testid="parcours-compile"]').element as HTMLButtonElement).disabled).toBe(true)
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    expect(wrapper.get('[data-testid="parcours-error"]').text()).toContain('nowhere')
  })

  it('compiles into a draft, links to the drafts and shows warnings and the XML as plain text', async () => {
    vi.mocked(api.getParcours).mockResolvedValue({ key: 'p', label: 'P', version: 3, definition, updatedAt: 't', updatedBy: 'u' })
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 3, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.compileParcours).mockResolvedValue({
      xml: '<definitions><script>alert(1)</script></definitions>', sha256: 'a'.repeat(64),
      warnings: ['step saisie: variable x is never written'], draftWritten: true, replacedExistingDraft: false,
    })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="parcours-compile"]').trigger('click')
    await flushPromises()
    expect(api.compileParcours).toHaveBeenCalledWith('p', false, false)
    expect(wrapper.find('[data-testid="parcours-draft-link"]').exists()).toBe(true)
    expect(wrapper.get('[data-testid="parcours-warnings"]').text()).toContain('never written')
    expect(wrapper.get('[data-testid="parcours-xml"]').text()).toContain('<script>alert(1)</script>')
    expect(wrapper.find('[data-testid="parcours-xml"] script').exists()).toBe(false)
  })

  it('a dry-run validates without announcing a draft', async () => {
    vi.mocked(api.getParcours).mockResolvedValue({ key: 'p', label: 'P', version: 1, definition, updatedAt: 't', updatedBy: 'u' })
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.compileParcours).mockResolvedValue({ xml: '<x/>', sha256: 'b'.repeat(64), warnings: [], draftWritten: false, replacedExistingDraft: false })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="parcours-validate"]').trigger('click')
    await flushPromises()
    expect(api.compileParcours).toHaveBeenCalledWith('p', true, false)
    expect(wrapper.find('[data-testid="parcours-draft-link"]').exists()).toBe(false)
    expect(wrapper.get('[data-testid="parcours-notice"]').text()).toContain('rien n’a été écrit')
  })

  it('a decision step edits conditions and a default destination', async () => {
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-new"]').trigger('click')
    await wrapper.get('[data-testid="step-add"]').trigger('click')
    await wrapper.get('[data-testid="step-kind"]').setValue('DECISION')
    expect(wrapper.findAll('[data-testid="branch"]')).toHaveLength(1)
    expect(wrapper.find('[data-testid="step-default"]').exists()).toBe(true)
    // « Fin » est une suite possible d'une branche et du « sinon » (registre §190).
    const endOf = (testid: string) => wrapper.get(`[data-testid="${testid}"]`).findAll('option').map((o) => o.attributes('value'))
    expect(endOf('step-default')).toContain('end')
    expect(endOf('branch-next')).toContain('end')
    await wrapper.get('button[aria-label="Retirer la condition"]').trigger('click')
    expect(wrapper.findAll('[data-testid="branch"]')).toHaveLength(0)
  })

  it('blocks compilation while the form has unsaved changes (the server compiles the saved version)', async () => {
    vi.mocked(api.getParcours).mockResolvedValue({ key: 'p', label: 'P', version: 1, definition, updatedAt: 't', updatedBy: 'u' })
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    expect((wrapper.get('[data-testid="parcours-compile"]').element as HTMLButtonElement).disabled).toBe(false)
    await wrapper.get('[data-testid="parcours-label"]').setValue('Autre libellé')
    expect((wrapper.get('[data-testid="parcours-compile"]').element as HTMLButtonElement).disabled).toBe(true)
    expect((wrapper.get('[data-testid="parcours-validate"]').element as HTMLButtonElement).disabled).toBe(true)
  })

  it('shows why the deployment would refuse a previewed BPMN and can ask to replace another author\'s draft', async () => {
    vi.mocked(api.getParcours).mockResolvedValue({ key: 'p', label: 'P', version: 1, definition, updatedAt: 't', updatedBy: 'u' })
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.previewParcours).mockResolvedValue({
      xml: '<x/>', sha256: 'd'.repeat(64), warnings: [], draftWritten: false, replacedExistingDraft: false, problem: 'unknown document template x',
    })
    vi.mocked(api.compileParcours).mockResolvedValue({ xml: '<x/>', sha256: 'e'.repeat(64), warnings: [], draftWritten: true, replacedExistingDraft: true })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="parcours-preview"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-testid="parcours-problem"]').text()).toContain('unknown document template x')
    await wrapper.get('[data-testid="parcours-replace"]').setValue(true)
    await wrapper.get('[data-testid="parcours-compile"]').trigger('click')
    await flushPromises()
    expect(api.compileParcours).toHaveBeenCalledWith('p', false, true)
    expect(wrapper.get('[data-testid="parcours-draft-link"]').text()).toContain('remplace')
  })

  it('deletes with the version it read, so a concurrent edit is reported instead of lost', async () => {
    vi.mocked(api.getParcours).mockResolvedValue({ key: 'p', label: 'P', version: 4, definition, updatedAt: 't', updatedBy: 'u' })
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 4, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.deleteParcours).mockResolvedValue()
    vi.spyOn(window, 'confirm').mockReturnValue(true)
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="parcours-delete"]').trigger('click')
    await flushPromises()
    expect(api.deleteParcours).toHaveBeenCalledWith('p', 4)
  })

  it('does not carry the replace-draft choice or a stale result into another parcours', async () => {
    vi.mocked(api.getParcours).mockResolvedValue({ key: 'p', label: 'P', version: 1, definition, updatedAt: 't', updatedBy: 'u' })
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.previewParcours).mockResolvedValue({ xml: '<x/>', sha256: 'f'.repeat(64), warnings: [], draftWritten: false, replacedExistingDraft: false })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="parcours-replace"]').setValue(true)
    await wrapper.get('[data-testid="parcours-preview"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="parcours-result"]').exists()).toBe(true)
    await wrapper.get('[data-testid="parcours-label"]').setValue('Modifié')
    expect(wrapper.find('[data-testid="parcours-result"]').exists()).toBe(false)
    await wrapper.findAll('button').find((b) => b.text() === 'Fermer')!.trigger('click')
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    expect((wrapper.get('[data-testid="parcours-replace"]').element as HTMLInputElement).checked).toBe(false)
  })

  it('draws the previewed BPMN as a diagram, the XML staying available as text', async () => {
    vi.mocked(api.getParcours).mockResolvedValue({ key: 'p', label: 'P', version: 1, definition, updatedAt: 't', updatedBy: 'u' })
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.previewParcours).mockResolvedValue({ xml: '<definitions id="d"/>', sha256: 'c'.repeat(64), warnings: [], draftWritten: false, replacedExistingDraft: false })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="parcours-preview"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="parcours-diagram"]').exists()).toBe(true)
    expect(importXML).toHaveBeenCalledWith('<definitions id="d"/>')
    expect(wrapper.get('[data-testid="parcours-xml"]').text()).toContain('<definitions id="d"/>')
  })

  it('works on a chosen dossier type: saved with the parcours, key suggested, mismatch with the type workflow reported', async () => {
    vi.mocked(api.saveParcours).mockResolvedValue({ key: 'permisRiverain', label: 'P', version: 1, definition, updatedAt: 't', updatedBy: 'u' })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-new"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="parcours-dossier-type"]').setValue('PERMIS')
    expect((wrapper.get('[data-testid="parcours-key"]').element as HTMLInputElement).value).toBe('permisRiverain')
    expect(wrapper.find('[data-testid="parcours-type-mismatch"]').exists()).toBe(false)
    await wrapper.get('[data-testid="parcours-key"]').setValue('autreCle')
    expect(wrapper.get('[data-testid="parcours-type-mismatch"]').text()).toContain('permisRiverain')
    await wrapper.get('[data-testid="parcours-label"]').setValue('P')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    expect(vi.mocked(api.saveParcours).mock.calls[0][2].dossierTypeCode).toBe('PERMIS')
  })

  it('edits field mappings as rows: targets come from the dossier type (no computed field), values can insert its fields', async () => {
    vi.mocked(api.saveParcours).mockResolvedValue({ key: 'p1', label: 'P', version: 1, definition, updatedAt: 't', updatedBy: 'u' })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-new"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="parcours-key"]').setValue('p1')
    await wrapper.get('[data-testid="parcours-label"]').setValue('P')
    await wrapper.get('[data-testid="parcours-dossier-type"]').setValue('PERMIS')
    await wrapper.get('[data-testid="step-add"]').trigger('click')
    await wrapper.get('[data-testid="step-kind"]').setValue('MAP_FIELDS')
    const targets = wrapper.get('[data-testid="mapping-field"]').findAll('option').map((o) => o.element.value)
    expect(targets).toEqual(['', 'adresse', 'montant', 'iban'])
    await wrapper.get('[data-testid="mapping-field"]').setValue('adresse')
    expect(wrapper.get('[data-testid="mapping-warning"]').text()).toContain('pas de valeur')
    const insert = wrapper.get('[data-testid="mapping-expression-insert"]')
    const offered = insert.findAll('option').map((o) => o.element.value)
    expect(offered).toContain('dossier.fields.montant')
    expect(offered).not.toContain('dossier.fields.iban')
    await insert.setValue('dossier.fields.montant')
    await flushPromises()
    expect(wrapper.find('[data-testid="mapping-warning"]').exists()).toBe(false)
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    expect(vi.mocked(api.saveParcours).mock.calls[0][2].steps[0].params).toEqual({ fieldMapping: 'adresse = dossier.fields.montant' })
  })

  it('reads an existing text mapping into rows and flags a field the dossier type does not declare', async () => {
    const mapped: api.ParcoursDefinition = {
      ...definition,
      dossierTypeCode: 'PERMIS',
      steps: [{ id: 'maj', kind: 'MAP_FIELDS', params: { fieldMapping: 'adresse = "x"\ninconnu = 1' }, next: null, branches: [], defaultNext: null }],
    }
    vi.mocked(api.getParcours).mockResolvedValue({ key: 'p', label: 'P', version: 1, definition: mapped, updatedAt: 't', updatedBy: 'u' })
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    expect(wrapper.findAll('[data-testid="mapping-row"]')).toHaveLength(2)
    expect(wrapper.get('[data-testid="mapping-warning"]').text()).toContain('inconnu')
    await wrapper.get('[data-testid="mapping-raw-toggle"]').setValue(true)
    expect((wrapper.get('[data-testid="mapping-raw"]').element as HTMLTextAreaElement).value).toBe('adresse = "x"\ninconnu = 1')
  })

  it('validates a formula while typing and offers the variables of the parcours to formulas and decisions', async () => {
    vi.useFakeTimers()
    try {
      vi.mocked(expressions.validateExpression).mockResolvedValue({ valid: false, message: 'unexpected token', position: 4 })
      const wrapper = mountView()
      await flushPromises()
      await wrapper.get('[data-testid="parcours-new"]').trigger('click')
      await flushPromises()
      await wrapper.get('[data-testid="step-add"]').trigger('click')
      await wrapper.get('[data-testid="param-schemaKey"]').setValue('avis')
      await wrapper.get('[data-testid="step-add"]').trigger('click')
      await wrapper.findAll('[data-testid="step-kind"]')[1].setValue('EXPRESSION')
      await wrapper.get('[data-testid="param-formula"]').setValue('1 +')
      await vi.advanceTimersByTimeAsync(500)
      await flushPromises()
      expect(expressions.validateExpression).toHaveBeenCalledWith('1 +')
      expect(wrapper.get('[data-testid="param-formula-status"]').text()).toContain('unexpected token')
      expect(wrapper.get('[data-testid="param-formula-insert"]').findAll('option').map((o) => o.element.value)).toContain('variables.decision')
      await wrapper.get('[data-testid="param-formulaResult"]').setValue('score')
      expect(wrapper.findAll('#parcours-variables option').map((o) => o.element.value)).toEqual(['decision', 'score'])
    } finally {
      vi.useRealTimers()
    }
  })

  // #315 (D-PARCOURS-HTTP) : opération du contrat, requête d'une instance `http-rest`, et mappage des sorties.
  it('#315 : offers the contract operations and the request of an http-rest connector step, and maps its outputs', async () => {
    const uuid = (n: number) => `${'a'.repeat(8)}-${'b'.repeat(4)}-${'c'.repeat(4)}-${'d'.repeat(4)}-${'e'.repeat(10)}${n}`
    const connectorStep = (instanceId: string): api.ParcoursStep => ({
      id: 'appel', kind: 'CONNECTOR', params: { connectorInstanceId: instanceId }, next: null, branches: [], defaultNext: null,
    })
    vi.mocked(resolver.resolveValueSource).mockImplementation(async (source, context) => {
      if (source === 'connectorOperations') {
        return (context as { instanceId: string }).instanceId === uuid(1)
          ? [{ value: 'getUser', label: 'Get a user' }, { value: 'dropTable', label: 'Drop a table' }]
          : null
      }
      return source === 'connectorInstances'
        ? [{ value: uuid(1), label: 'API utilisateurs' }, { value: uuid(2), label: 'Stockage' }]
        : [{ value: 'avis', label: 'Avis' }]
    })
    vi.mocked(admin.getConnector).mockImplementation(async (id: string) => ({ connectorType: id === uuid(1) ? 'http-rest' : 'document-storage' } as never))
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({
      key: 'p', label: 'P', version: 1, updatedAt: 't', updatedBy: 'u',
      definition: { ...definition, dossierTypeCode: 'PERMIS', steps: [connectorStep(uuid(1))] },
    })
    vi.mocked(api.saveParcours).mockResolvedValue({ key: 'p', label: 'P', version: 2, definition, updatedAt: 't', updatedBy: 'u' })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    expect(resolver.resolveValueSource).toHaveBeenCalledWith('connectorOperations', { instanceId: uuid(1) })
    const operations = wrapper.get('select[data-testid="param-connectorOperation"]').findAll('option').map((o) => o.element.value)
    expect(operations).toEqual(['', 'getUser', 'dropTable'])
    await wrapper.get('select[data-testid="param-connectorOperation"]').setValue('getUser')
    await wrapper.get('[data-testid="param-connectorRequest"]').setValue('{"body": {"name": dossier.fields.adresse}}')
    expect(wrapper.get('[data-testid="connector-secrets-hint"]').text()).toContain('connecteur')
    // « Mapper les sorties » insère juste après une étape qui lit `connectorResult.json`.
    await wrapper.get('[data-testid="add-output-mapping"]').trigger('click')
    expect(wrapper.findAll('[data-testid="parcours-step"]')).toHaveLength(2)
    expect(wrapper.findAll('[data-testid="step-kind"]')[1].element as HTMLSelectElement).toHaveProperty('value', 'MAP_FIELDS')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps
    expect(saved[0].params).toEqual({ connectorInstanceId: uuid(1), connectorOperation: 'getUser', connectorRequest: '{"body": {"name": dossier.fields.adresse}}' })
    // Relecture #315 (point 1) : un `next` null reste null — l'étape insérée suit déjà dans l'ordre.
    expect(saved[0].next).toBe(null)
    expect(saved[1].kind).toBe('MAP_FIELDS')
    // Le `next` de l'étape insérée reste `null` s'il l'était sur l'étape appelée (revue M2).
    expect(saved[1].next).toBe(null)
  })

  it('#315 : hides the fields without a contract and clears the operation when the connector instance changes', async () => {
    const uuid = (n: number) => `${'a'.repeat(8)}-${'b'.repeat(4)}-${'c'.repeat(4)}-${'d'.repeat(4)}-${'e'.repeat(10)}${n}`
    vi.mocked(resolver.resolveValueSource).mockImplementation(async (source, context) =>
      source === 'connectorOperations' && (context as { instanceId: string }).instanceId === uuid(1)
        ? [{ value: 'getUser', label: 'Get a user' }]
        : source === 'connectorOperations'
          ? null
          : source === 'connectorInstances'
            ? [{ value: uuid(1), label: 'API utilisateurs' }, { value: uuid(2), label: 'Stockage' }]
            : [{ value: 'avis', label: 'Avis' }])
    vi.mocked(admin.getConnector).mockResolvedValue({ connectorType: 'document-storage' } as never)
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({
      key: 'p', label: 'P', version: 1, updatedAt: 't', updatedBy: 'u',
      definition: { ...definition, steps: [{ id: 'appel', kind: 'CONNECTOR', params: { connectorInstanceId: uuid(1) }, next: null, branches: [], defaultNext: null }] },
    })
    vi.mocked(api.saveParcours).mockResolvedValue({ key: 'p', label: 'P', version: 2, definition, updatedAt: 't', updatedBy: 'u' })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    await wrapper.get('select[data-testid="param-connectorOperation"]').setValue('getUser')
    // Une instance sans contrat (un stockage de documents ici) n'affiche ni opération ni requête.
    await wrapper.get('select[data-testid="param-connectorInstanceId"]').setValue(uuid(2))
    await flushPromises()
    expect(wrapper.find('[data-testid="param-connectorOperation"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid="param-connectorRequest"]').exists()).toBe(false)
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    expect(vi.mocked(api.saveParcours).mock.calls[0][2].steps[0].params).toEqual({ connectorInstanceId: uuid(2) })
  })

  // #315, revue M1 : l'opération s'efface sur l'événement de changement du sélecteur d'instance,
  // pas en comparant des identifiants d'étapes mémorisés — renommer une étape ne doit rien effacer.
  it('#315 : keeps the operation when a step is deleted and another one is renamed to its id', async () => {
    const uuid = (n: number) => `${'a'.repeat(8)}-${'b'.repeat(4)}-${'c'.repeat(4)}-${'d'.repeat(4)}-${'e'.repeat(10)}${n}`
    vi.mocked(resolver.resolveValueSource).mockImplementation(async (source, context) =>
      source === 'connectorOperations' && (context as { instanceId: string }).instanceId === uuid(1)
        ? [{ value: 'getUser', label: 'Get a user' }]
        : source === 'connectorOperations'
          ? null
          : source === 'connectorInstances'
            ? [{ value: uuid(1), label: 'API utilisateurs' }, { value: uuid(2), label: 'Stockage' }]
            : [{ value: 'avis', label: 'Avis' }])
    vi.mocked(admin.getConnector).mockImplementation(async (id: string) => ({ connectorType: id === uuid(1) ? 'http-rest' : 'document-storage' } as never))
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({
      key: 'p', label: 'P', version: 1, updatedAt: 't', updatedBy: 'u',
      definition: { ...definition, steps: [
        { id: 'appel', kind: 'CONNECTOR', params: { connectorInstanceId: uuid(2) }, next: null, branches: [], defaultNext: null },
        { id: 'appel2', kind: 'CONNECTOR', params: { connectorInstanceId: uuid(1), connectorOperation: 'getUser' }, next: null, branches: [], defaultNext: null },
        { id: 'verif', kind: 'CONNECTOR', params: { connectorInstanceId: uuid(1) }, next: null, branches: [], defaultNext: null },
      ] },
    })
    vi.mocked(api.saveParcours).mockResolvedValue({ key: 'p', label: 'P', version: 2, definition, updatedAt: 't', updatedBy: 'u' })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    // Supprimer `appel`, renommer `appel2` en `appel`, puis toucher l'instance d'une autre étape.
    await wrapper.findAll('[data-testid="step-remove"]')[0].trigger('click')
    await wrapper.findAll('[data-testid="step-id"]')[0].setValue('appel')
    await wrapper.findAll('select[data-testid="param-connectorInstanceId"]')[1].setValue(uuid(2))
    await flushPromises()
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps
    expect(saved.find((s) => s.id === 'appel')?.params.connectorOperation).toBe('getUser')
  })

  // #315, revue M2 : supprimer une étape (y compris celle insérée par « Mapper les sorties ») ne laisse aucune référence morte.
  it('#315 : removing a step after mapping re-points every reference to its successor', async () => {
    const uuid = (n: number) => `${'a'.repeat(8)}-${'b'.repeat(4)}-${'c'.repeat(4)}-${'d'.repeat(4)}-${'e'.repeat(10)}${n}`
    vi.mocked(resolver.resolveValueSource).mockImplementation(async (source, context) =>
      source === 'connectorOperations' && (context as { instanceId: string }).instanceId === uuid(1)
        ? [{ value: 'getUser', label: 'Get a user' }]
        : source === 'connectorOperations'
          ? null
          : source === 'connectorInstances'
            ? [{ value: uuid(1), label: 'API utilisateurs' }]
            : [{ value: 'avis', label: 'Avis' }])
    vi.mocked(admin.getConnector).mockResolvedValue({ connectorType: 'http-rest' } as never)
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({
      key: 'p', label: 'P', version: 1, updatedAt: 't', updatedBy: 'u',
      definition: { ...definition, steps: [
        { id: 'appel', kind: 'CONNECTOR', params: { connectorInstanceId: uuid(1), connectorOperation: 'getUser' }, next: 'fin', branches: [], defaultNext: null },
        { id: 'milieu', kind: 'QUESTION', params: { schemaKey: 'avis' }, next: 'appel', branches: [], defaultNext: null },
        { id: 'fin', kind: 'QUESTION', params: { schemaKey: 'avis' }, next: null, branches: [], defaultNext: null },
      ] },
    })
    vi.mocked(api.saveParcours).mockResolvedValue({ key: 'p', label: 'P', version: 2, definition, updatedAt: 't', updatedBy: 'u' })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    // « Mapper les sorties » insère une étape : appel → insérée → fin, milieu vise toujours appel.
    await wrapper.findAll('[data-testid="add-output-mapping"]')[0].trigger('click')
    // Relecture #315 (point 1) : un `next` explicite vise l'étape insérée.
    const mid = (wrapper.getComponent(ParcoursStepsEditor).props('definition') as api.ParcoursDefinition).steps
    const inserted = mid.find((s) => !['appel', 'milieu', 'fin'].includes(s.id))?.id
    expect(inserted).toBeDefined()
    expect(mid.find((s) => s.id === 'appel')?.next).toBe(inserted)
    expect(mid.find((s) => s.id === inserted)?.next).toBe('fin')
    // Supprimer `appel` : ce qui le visait vise son successeur, l'étape insérée.
    await wrapper.findAll('[data-testid="step-remove"]')[0].trigger('click')
    // Supprimer l'étape insérée : ce qui la visait vise son successeur `fin`.
    await wrapper.findAll('[data-testid="step-remove"]')[0].trigger('click')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps
    expect(saved.map((s) => s.id)).toEqual(['milieu', 'fin'])
    expect(saved[0].next).toBe('fin')
    const ids = new Set(saved.map((s) => s.id))
    for (const s of saved) {
      if (s.next != null) expect(ids.has(s.next as string)).toBe(true)
      if (s.defaultNext != null) expect(ids.has(s.defaultNext as string)).toBe(true)
      for (const b of s.branches ?? []) expect(ids.has(b.next as string)).toBe(true)
    }
  })

  // Relecture #315 (point 2, N4/N5) : supprimer une étape ne change pas le sens métier en silence —
  // un `next` explicite vise le successeur (le `next` de l'étape supprimée, sinon l'étape suivante),
  // jamais une étape vers elle-même ; branches et `defaultNext` sont vidés, l'utilisateur choisit.
  const openParcoursWith = async (steps: api.ParcoursStep[]) => {
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: steps.length, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({ key: 'p', label: 'P', version: 1, updatedAt: 't', updatedBy: 'u', definition: { ...definition, steps } })
    vi.mocked(api.saveParcours).mockResolvedValue({ key: 'p', label: 'P', version: 2, definition, updatedAt: 't', updatedBy: 'u' })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    return wrapper
  }

  it('#315 : removing an ordinary step re-points explicit references and empties branches and defaultNext', async () => {
    const q = (id: string, next: string | null = null): api.ParcoursStep =>
      ({ id, kind: 'QUESTION', params: { schemaKey: 'avis' }, next, branches: [], defaultNext: null })
    const wrapper = await openParcoursWith([
      { id: 'appel', kind: 'CONNECTOR', params: { connectorInstanceId: 'i' }, next: 'fin', branches: [], defaultNext: null },
      { id: 'choix', kind: 'DECISION', params: {}, next: null, defaultNext: 'appel', branches: [{ variable: 'avis', operator: 'EQ', value: 'oui', next: 'appel' }] },
      q('milieu', 'appel'),
      q('fin'),
    ])
    await wrapper.findAll('[data-testid="step-remove"]')[0].trigger('click')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps
    // le `next` explicite de l'étape supprimée devient le successeur des références
    expect(saved.find((s) => s.id === 'milieu')?.next).toBe('fin')
    // branches et `defaultNext` sont vidés : l'utilisateur choisit (le serveur refuse une valeur vide)
    expect(saved.find((s) => s.id === 'choix')?.branches?.[0]?.next).toBe('')
    expect(saved.find((s) => s.id === 'choix')?.defaultNext).toBe(null)
  })

  it('#315 : removing a step never leaves a self-reference and tells the user a next was cleared', async () => {
    const q = (id: string, next: string | null = null): api.ParcoursStep =>
      ({ id, kind: 'QUESTION', params: { schemaKey: 'avis' }, next, branches: [], defaultNext: null })
    // a puis b(next a) : supprimer a rebrancherait b vers elle-même — la référence est vidée, avec un message.
    const wrapper = await openParcoursWith([q('a'), q('b', 'a')])
    await wrapper.findAll('[data-testid="step-remove"]')[0].trigger('click')
    expect(wrapper.find('[data-testid="remove-next-hint"]').exists()).toBe(true)
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps
    expect(saved.map((s) => s.id)).toEqual(['b'])
    expect(saved[0].next).toBe(null)
  })

  it('#315 : removing a DECISION clears its references for the user to choose', async () => {
    const q = (id: string, next: string | null = null): api.ParcoursStep =>
      ({ id, kind: 'QUESTION', params: { schemaKey: 'avis' }, next, branches: [], defaultNext: null })
    const wrapper = await openParcoursWith([
      q('avant', 'choix'),
      { id: 'choix', kind: 'DECISION', params: {}, next: null, defaultNext: 'apres', branches: [{ variable: 'avis', operator: 'EQ', value: 'oui', next: 'apres' }] },
      q('apres'),
    ])
    await wrapper.findAll('[data-testid="step-remove"]')[1].trigger('click')
    expect(wrapper.find('[data-testid="remove-next-hint"]').exists()).toBe(true)
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps
    expect(saved.map((s) => s.id)).toEqual(['avant', 'apres'])
    // une DECISION n'a pas de successeur évident : la référence explicite est vidée, l'utilisateur choisit
    expect(saved[0].next).toBe(null)
  })

  it('#315 : an implicit predecessor takes the explicit next of the removed step', async () => {
    const q = (id: string, next: string | null = null): api.ParcoursStep =>
      ({ id, kind: 'QUESTION', params: { schemaKey: 'avis' }, next, branches: [], defaultNext: null })
    // a (suite implicite), b (next explicite d), c, d : supprimer b — a reprend le next explicite de b, pas c.
    const wrapper = await openParcoursWith([q('a'), q('b', 'd'), q('c'), q('d')])
    await wrapper.findAll('[data-testid="step-remove"]')[1].trigger('click')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps
    expect(saved.map((s) => s.id)).toEqual(['a', 'c', 'd'])
    expect(saved[0].next).toBe('d')
  })

  // Relecture #315 (point 1a) : le next explicite de l'étape supprimée peut boucler sur son prédécesseur implicite —
  // lui poser ce next créerait une étape qui se vise elle-même : il reste null (« étape suivante »), avec un message.
  it('#315 : an implicit predecessor never takes a next that loops back to itself', async () => {
    const q = (id: string, next: string | null = null): api.ParcoursStep =>
      ({ id, kind: 'QUESTION', params: { schemaKey: 'avis' }, next, branches: [], defaultNext: null })
    // a (suite implicite), b (next explicite a) : supprimer b — a ne doit pas viser a.
    const wrapper = await openParcoursWith([q('a'), q('b', 'a')])
    await wrapper.findAll('[data-testid="step-remove"]')[1].trigger('click')
    expect(wrapper.find('[data-testid="remove-next-hint"]').exists()).toBe(true)
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps
    expect(saved.map((s) => s.id)).toEqual(['a'])
    expect(saved[0].next).toBe(null)
  })

  // Relecture #315 (point 1b) : une DECISION n'a jamais de next (le serveur le refuse) — ce n'est jamais un
  // prédécesseur implicite : supprimer l'étape qui la suit ne lui pose pas de next qui bloquerait l'enregistrement.
  it('#315 : a DECISION is never an implicit predecessor', async () => {
    const q = (id: string, next: string | null = null): api.ParcoursStep =>
      ({ id, kind: 'QUESTION', params: { schemaKey: 'avis' }, next, branches: [], defaultNext: null })
    const wrapper = await openParcoursWith([
      { id: 'choix', kind: 'DECISION', params: {}, next: null, defaultNext: 'b', branches: [{ variable: 'avis', operator: 'EQ', value: 'oui', next: 'b' }] },
      q('b', 'c'),
      q('c'),
    ])
    await wrapper.findAll('[data-testid="step-remove"]')[1].trigger('click')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps
    expect(saved.map((s) => s.id)).toEqual(['choix', 'c'])
    expect(saved.find((s) => s.id === 'choix')?.next).toBe(null)
    // ses références vers l'étape supprimée sont vidées : l'utilisateur choisit
    expect(saved.find((s) => s.id === 'choix')?.defaultNext).toBe(null)
    expect(saved.find((s) => s.id === 'choix')?.branches?.[0]?.next).toBe('')
  })

  // Relecture #315 (point 1, tournée complète) : quelle que soit l'étape supprimée, le graphe reste cohérent —
  // aucune étape ne se vise elle-même, aucune référence morte, aucune DECISION avec un next.
  it('#315 : after any removal the graph stays consistent', async () => {
    const q = (id: string, next: string | null = null): api.ParcoursStep =>
      ({ id, kind: 'QUESTION', params: { schemaKey: 'avis' }, next, branches: [], defaultNext: null })
    const steps: api.ParcoursStep[] = [
      q('a', 'b'),
      { id: 'choix', kind: 'DECISION', params: {}, next: null, defaultNext: 'c', branches: [{ variable: 'avis', operator: 'EQ', value: 'oui', next: 'b' }] },
      q('b', 'd'),
      q('x'),
      q('y', 'x'),
      q('c'),
      q('d', 'a'),
    ]
    for (let i = 0; i < steps.length; i++) {
      // l'éditeur modifie la définition en place : chaque suppression part d'une copie profonde
      const wrapper = await openParcoursWith(steps.map((s) => ({
        ...s, params: { ...s.params }, branches: s.branches?.map((b) => ({ ...b })),
      })))
      await wrapper.findAll('[data-testid="step-remove"]')[i].trigger('click')
      await wrapper.get('form').trigger('submit.prevent')
      await flushPromises()
      const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps
      const ids = new Set(saved.map((s) => s.id))
      expect(saved.length, `suppression #${i}`).toBe(steps.length - 1)
      for (const s of saved) {
        if (s.next != null) {
          expect(ids.has(s.next) || s.next === 'end', `next de ${s.id} après la suppression #${i}`).toBe(true)
          expect(s.next, `${s.id} ne se vise pas elle-même (#${i})`).not.toBe(s.id)
        }
        if (s.kind === 'DECISION') expect(s.next, `la DECISION ${s.id} n'a pas de next (#${i})`).toBe(null)
        if (s.defaultNext != null) expect(ids.has(s.defaultNext), `defaultNext de ${s.id} (#${i})`).toBe(true)
        for (const b of s.branches ?? []) {
          if (b.next) expect(ids.has(b.next) || b.next === 'end', `branche de ${s.id} (#${i})`).toBe(true)
        }
      }
    }
  })

  // Relecture #315 (N6) : « Mapper les sorties » n'est proposé que si l'étape porte une opération ou une requête —
  // l'ancienne forme (instance seule) reste synchrone, il n'y a rien à mapper.
  it('#315 : offers output mapping only when the step has an operation or a request', async () => {
    const wrapper = await openParcoursWith([
      { id: 'nu', kind: 'CONNECTOR', params: { connectorInstanceId: 'i' }, next: null, branches: [], defaultNext: null },
    ])
    expect(wrapper.find('[data-testid="add-output-mapping"]').exists()).toBe(false)
  })

  // #315, revue M4 : type d'instance inconnu (accès refusé) — la requête s'affiche au lieu d'être masquée.
  it('#315 : shows the request when the connector type is unknown', async () => {
    const uuid = (n: number) => `${'a'.repeat(8)}-${'b'.repeat(4)}-${'c'.repeat(4)}-${'d'.repeat(4)}-${'e'.repeat(10)}${n}`
    vi.mocked(resolver.resolveValueSource).mockImplementation(async (source) =>
      source === 'connectorInstances' ? [{ value: uuid(1), label: 'API utilisateurs' }] : [{ value: 'avis', label: 'Avis' }])
    vi.mocked(admin.getConnector).mockRejectedValue(new Error('access denied'))
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({
      key: 'p', label: 'P', version: 1, updatedAt: 't', updatedBy: 'u',
      definition: { ...definition, steps: [{ id: 'appel', kind: 'CONNECTOR', params: { connectorInstanceId: uuid(1) }, next: null, branches: [], defaultNext: null }] },
    })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    expect(wrapper.find('[data-testid="param-connectorRequest"]').exists()).toBe(true)
  })

  // #315, revue B3 : la requête écrite reste au changement d'instance, avec un indice, jusqu'à ce qu'elle soit retouchée.
  it('#315 : keeps the written request when the instance changes and warns until it is edited', async () => {
    const uuid = (n: number) => `${'a'.repeat(8)}-${'b'.repeat(4)}-${'c'.repeat(4)}-${'d'.repeat(4)}-${'e'.repeat(10)}${n}`
    vi.mocked(resolver.resolveValueSource).mockImplementation(async (source, context) =>
      source === 'connectorOperations' && (context as { instanceId: string }).instanceId === uuid(1)
        ? [{ value: 'getUser', label: 'Get a user' }]
        : source === 'connectorOperations'
          ? null
          : source === 'connectorInstances'
            ? [{ value: uuid(1), label: 'API utilisateurs' }, { value: uuid(2), label: 'Stockage' }]
            : [{ value: 'avis', label: 'Avis' }])
    vi.mocked(admin.getConnector).mockImplementation(async (id: string) => ({ connectorType: id === uuid(1) ? 'http-rest' : 'document-storage' } as never))
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({
      key: 'p', label: 'P', version: 1, updatedAt: 't', updatedBy: 'u',
      definition: { ...definition, steps: [{ id: 'appel', kind: 'CONNECTOR', params: { connectorInstanceId: uuid(1), connectorOperation: 'getUser', connectorRequest: "{'body': dossier.fields.adresse}" }, next: null, branches: [], defaultNext: null }] },
    })
    vi.mocked(api.saveParcours).mockResolvedValue({ key: 'p', label: 'P', version: 2, definition, updatedAt: 't', updatedBy: 'u' })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    await wrapper.get('select[data-testid="param-connectorInstanceId"]').setValue(uuid(2))
    await flushPromises()
    expect(wrapper.find('[data-testid="stale-request-hint"]').exists()).toBe(true)
    // Retoucher la requête fait disparaître l'indice.
    await wrapper.get('[data-testid="param-connectorRequest"]').setValue("{'body': dossier.fields.autre}")
    expect(wrapper.find('[data-testid="stale-request-hint"]').exists()).toBe(false)
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps[0]
    expect(saved.params).toEqual({ connectorInstanceId: uuid(2), connectorRequest: "{'body': dossier.fields.autre}" })
  })

  // #315, revue B3 : un rechargement vide les caches d'instances et relit le contexte connecteur.
  it('#315 : reload clears the connector caches and reads them again', async () => {
    const uuid = (n: number) => `${'a'.repeat(8)}-${'b'.repeat(4)}-${'c'.repeat(4)}-${'d'.repeat(4)}-${'e'.repeat(10)}${n}`
    vi.mocked(resolver.resolveValueSource).mockImplementation(async (source, context) =>
      source === 'connectorOperations' && (context as { instanceId: string }).instanceId === uuid(1)
        ? [{ value: 'getUser', label: 'Get a user' }]
        : source === 'connectorInstances'
          ? [{ value: uuid(1), label: 'API utilisateurs' }]
          : [{ value: 'avis', label: 'Avis' }])
    vi.mocked(admin.getConnector).mockResolvedValue({ connectorType: 'http-rest' } as never)
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({
      key: 'p', label: 'P', version: 1, updatedAt: 't', updatedBy: 'u',
      definition: { ...definition, steps: [{ id: 'appel', kind: 'CONNECTOR', params: { connectorInstanceId: uuid(1) }, next: null, branches: [], defaultNext: null }] },
    })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    expect(admin.getConnector).toHaveBeenCalledTimes(1)
    wrapper.findComponent(ParcoursStepsEditor).vm.reload()
    await flushPromises()
    expect(admin.getConnector).toHaveBeenCalledTimes(2)
    expect(resolver.resolveValueSource).toHaveBeenCalledWith('connectorOperations', { instanceId: uuid(1) })
  })

  // ---- #315, lot 2 : rappel et expiration sur une question ou une étape externe ------------------------------

  const q2 = (id: string, params: api.ParcoursStep['params'] = { schemaKey: 'avis' }, next: string | null = null): api.ParcoursStep =>
    ({ id, kind: 'QUESTION', params, next, branches: [], defaultNext: null })

  it('#315 lot 2 : offers the collapsed timer block only on QUESTION and EXTERNAL, open when a timer is set', async () => {
    const wrapper = await openParcoursWith([
      q2('q'),
      { id: 't', kind: 'EXTERNAL', params: { schemaKey: 'avis', portalRecipient: 'dossierField:adresse' }, next: null, branches: [], defaultNext: null },
      { id: 'd', kind: 'DOCUMENT', params: { documentType: 'courrier' }, next: null, branches: [], defaultNext: null },
      q2('expire', { schemaKey: 'avis', timeoutAfter: 'P1D', timeoutNext: 'end' }),
    ])
    const timers = wrapper.findAll('[data-testid="step-timers"]')
    expect(timers).toHaveLength(3)
    // rien de réglé : replié ; un minuteur réglé : ouvert pour ne pas le cacher
    expect((timers[0].element as HTMLDetailsElement).open).toBe(false)
    expect((timers[2].element as HTMLDetailsElement).open).toBe(true)
    expect(wrapper.find('[data-testid="param-reminderAfter-amount"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="param-timeoutNext"]').exists()).toBe(true)
  })

  it('#315 lot 2 : edits a duration by number and unit, with the ISO fallback visible and editable', async () => {
    const wrapper = await openParcoursWith([q2('q')])
    const amount = () => wrapper.get('[data-testid="param-reminderAfter-amount"]')
    const unit = () => wrapper.get('[data-testid="param-reminderAfter-unit"]')
    const iso = () => wrapper.get('[data-testid="param-reminderAfter-iso"]')
    const step = () => (wrapper.getComponent(ParcoursStepsEditor).props('definition') as api.ParcoursDefinition).steps[0]

    // nombre + unité (heures par défaut) : la durée ISO se répercute dans le repli
    await amount().setValue('2')
    expect(step().params.reminderAfter).toBe('PT2H')
    expect((iso().element as HTMLInputElement).value).toBe('PT2H')
    // changer d'unité convertit la valeur simple
    await unit().setValue('days')
    expect(step().params.reminderAfter).toBe('P2D')
    // le repli ISO reste modifiable : une valeur simple redécompose nombre et unité
    await iso().setValue('P3D')
    expect(step().params.reminderAfter).toBe('P3D')
    expect((amount().element as HTMLInputElement).value).toBe('3')
    expect((unit().element as HTMLSelectElement).value).toBe('days')
    // une durée composite (PT1H30M) passe par le repli seul : le nombre reste vide, la valeur reste
    await iso().setValue('PT1H30M')
    expect(step().params.reminderAfter).toBe('PT1H30M')
    expect((amount().element as HTMLInputElement).value).toBe('')
    // effacer le nombre supprime la durée au lieu de laisser une chaîne vide refusée à la compilation
    await amount().setValue('')
    expect(step().params.reminderAfter).toBeUndefined()
    await iso().setValue('')
    expect(step().params.reminderAfter).toBeUndefined()
  })

  it('#315 lot 2 : edits the reminder and the expiration, and saves exactly what is filled', async () => {
    // les destinataires proposés viennent des champs du type de dossier du parcours
    vi.mocked(api.listParcours).mockResolvedValue([{ key: 'p', label: 'P', version: 1, steps: 1, updatedAt: 't', updatedBy: 'u' }])
    vi.mocked(api.getParcours).mockResolvedValue({ key: 'p', label: 'P', version: 1, updatedAt: 't', updatedBy: 'u',
      definition: { ...definition, dossierTypeCode: 'PERMIS', steps: [q2('q')] } })
    vi.mocked(api.saveParcours).mockResolvedValue({ key: 'p', label: 'P', version: 2, definition, updatedAt: 't', updatedBy: 'u' })
    const wrapper = mountView()
    await flushPromises()
    await wrapper.get('[data-testid="parcours-open-p"]').trigger('click')
    await flushPromises()
    await wrapper.get('[data-testid="param-reminderAfter-amount"]').setValue('45')
    await wrapper.get('[data-testid="param-reminderAfter-unit"]').setValue('minutes')
    await wrapper.get('[data-testid="param-reminderTo"]').setValue('dossierField:adresse')
    await wrapper.get('[data-testid="param-reminderSubject"]').setValue('Pensez à répondre')
    await wrapper.get('[data-testid="param-reminderBody"]').setValue('Merci de compléter le dossier.')
    await wrapper.get('[data-testid="param-timeoutAfter-amount"]').setValue('2')
    await wrapper.get('[data-testid="param-timeoutAfter-unit"]').setValue('days')
    await wrapper.get('[data-testid="param-timeoutNext"]').setValue('end')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps[0]
    expect(saved.params).toEqual({
      schemaKey: 'avis',
      reminderAfter: 'PT45M',
      reminderTo: 'dossierField:adresse',
      reminderSubject: 'Pensez à répondre',
      reminderBody: 'Merci de compléter le dossier.',
      timeoutAfter: 'P2D',
      timeoutNext: 'end',
    })
  })

  it('#315 lot 2 : removing the target of a timeout clears timeoutNext like a defaultNext', async () => {
    const wrapper = await openParcoursWith([
      q2('q', { schemaKey: 'avis', timeoutAfter: 'P1D', timeoutNext: 'cible' }),
      q2('cible'),
    ])
    await wrapper.findAll('[data-testid="step-remove"]')[1].trigger('click')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const saved = vi.mocked(api.saveParcours).mock.calls[0][2].steps
    expect(saved.map((s) => s.id)).toEqual(['q'])
    expect(saved[0].params.timeoutNext).toBeUndefined()
    expect(saved[0].params.timeoutAfter).toBe('P1D')
  })

  it('#315 relecture lot 2 : a leftover expiration duration without target shows on the step what is missing', async () => {
    const wrapper = await openParcoursWith([
      q2('q', { schemaKey: 'avis', timeoutAfter: 'P1D', timeoutNext: 'cible' }),
      q2('cible'),
    ])
    // cible réglée : aucun avertissement
    expect(wrapper.find('[data-testid="timeout-missing-target"]').exists()).toBe(false)
    // la cible est supprimée alors que la durée reste : l'étape montre ce qui manque, au lieu d'un refus sans repère
    await wrapper.findAll('[data-testid="step-remove"]')[1].trigger('click')
    const warning = wrapper.get('[data-testid="timeout-missing-target"]')
    expect(warning.text()).toContain('cible')
    // réparer la cible fait disparaître l'avertissement
    await wrapper.get('[data-testid="param-timeoutNext"]').setValue('end')
    expect(wrapper.find('[data-testid="timeout-missing-target"]').exists()).toBe(false)
  })

  it('#315 relecture lot 2 : the reminder block documents the default subject and body on screen', async () => {
    const wrapper = await openParcoursWith([
      q2('q', { schemaKey: 'avis', reminderAfter: 'PT1H', reminderTo: 'participant@example.org' }),
    ])
    // aucun objet ni corps saisi : les textes par défaut sont documentés à l'écran
    const defaults = wrapper.get('[data-testid="reminder-defaults"]')
    expect(defaults.text()).toContain('Rappel :')
    expect(defaults.text()).toContain('attendue')
    // objet et corps saisis : plus rien à documenter
    await wrapper.get('[data-testid="param-reminderSubject"]').setValue('Pensez à répondre')
    await wrapper.get('[data-testid="param-reminderBody"]').setValue('Merci de compléter le dossier.')
    expect(wrapper.find('[data-testid="reminder-defaults"]').exists()).toBe(false)
  })
})

import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import DossierTypesAdminView from './DossierTypesAdminView.vue'
import * as api from '@/api/dossierTypes'
import * as workflowApi from '@/api/workflows'
import * as groupApi from '@/api/userGroups'
import * as retentionApi from '@/api/retentionSettings'
import * as slaApi from '@/api/slaSettings'
import * as webhookApi from '@/api/notificationWebhooks'
import * as adminApi from '@/api/admin'
import { routes } from '@/app/routes'
import { asPage } from '@/api/page'
import type { Component } from 'vue'

vi.mock('@/api/dossierTypes')
vi.mock('@/api/retentionSettings')
vi.mock('@/api/slaSettings')
vi.mock('@/api/notificationWebhooks')
vi.mock('@/api/admin')
vi.mock('@/api/workflows', () => ({
  listAllWorkflowTypeConfigs: vi.fn(),
}))
vi.mock('@/api/userGroups', () => ({
  listUserDirectory: vi.fn(),
}))

const sampleType = {
  id: '1',
  tenantId: 't',
  code: 'CLAIM',
  label: 'Sinistre',
  workflowKey: 'wf',
  active: true,
  allowUnknownFields: false,
  fieldDefinitions: [],
  retentionDays: null,
  retentionNever: false,
  slaTargetHours: 48,
}

async function mountView(component: Component, path = '/admin/dossier-types') {
  const router = createRouter({ history: createMemoryHistory(), routes })
  await router.push(path)
  await router.isReady()
  const wrapper = mount(component, { global: { plugins: [router] } })
  return { wrapper, router }
}

describe('DossierTypesAdminView', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(api.listDossierTypes).mockResolvedValue(asPage([sampleType]))
    vi.mocked(retentionApi.getRetentionSettings).mockRejectedValue({
      response: { status: 404, data: { detail: 'not found', status: 404 } },
    })
    vi.mocked(slaApi.getSlaSettings).mockRejectedValue({
      response: { status: 404, data: { detail: 'not found', status: 404 } },
    })
    vi.mocked(webhookApi.listNotificationWebhooks).mockResolvedValue(
      asPage([
        {
          id: 'wh-1',
          tenantId: 't',
          name: 'Ops',
          targetUrl: 'https://example.com/hook',
          secret: null,
          secretConfigured: true,
          enabled: true,
          createdAt: '2026-01-01T00:00:00Z',
          updatedAt: '2026-01-01T00:00:00Z',
        },
      ]),
    )
    vi.mocked(adminApi.listDocumentTemplates).mockResolvedValue(
      asPage([{ templateKey: 'invoice', status: 'ACTIVE' } as never]),
    )
  })

  it('§179 : propose les workflows, les types et les utilisateurs à la place des identifiants à saisir', async () => {
    vi.mocked(workflowApi.listAllWorkflowTypeConfigs).mockResolvedValue([{ workflowKey: 'wf', label: 'Validation' } as never])
    vi.mocked(api.listAllDossierTypes).mockResolvedValue([sampleType as never])
    vi.mocked(groupApi.listUserDirectory).mockResolvedValue([{ userId: 'u-1', displayName: 'Alice', email: null }])
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()

    const labels = (testid: string) => wrapper.get(`select[data-testid="${testid}"]`).findAll('option').map((o) => o.text())
    expect(labels('type-workflow-key')).toContain('Validation (wf)')
    expect(labels('acl-code')).toContain('Sinistre (CLAIM)')
    expect(labels('acl-user')).toContain('Alice (u-1)')

    await wrapper.get('[data-testid="acl-code"]').setValue('CLAIM')
    await wrapper.get('[data-testid="acl-user"]').setValue('u-1')
    await wrapper.get('[data-testid="acl-form"]').trigger('submit.prevent')
    await flushPromises()
    expect(api.grantDossierTypeAcl).toHaveBeenCalledWith('CLAIM', 'u-1', 'VIEW')
  })

  it('lists types and can create with retention inherit', async () => {
    vi.mocked(api.createDossierType).mockResolvedValue({
      id: '2',
      tenantId: 't',
      code: 'NEW',
      label: 'New',
      workflowKey: 'wf2',
      active: true,
      allowUnknownFields: false,
      fieldDefinitions: [],
      retentionDays: null,
      retentionNever: false,
    })
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    expect(wrapper.text()).toContain('CLAIM')
    expect(wrapper.text()).toContain('Rétention tenant')
    expect(wrapper.text()).toContain('héritage')
    const createForm = wrapper.get('[data-testid="type-create-form"]')
    const inputs = createForm.findAll('input')
    await inputs[0].setValue('NEW')
    await inputs[1].setValue('New')
    await inputs[2].setValue('wf2')
    await createForm.trigger('submit.prevent')
    await flushPromises()
    expect(api.createDossierType).toHaveBeenCalledWith(
      expect.objectContaining({
        code: 'NEW',
        retentionDays: null,
        retentionNever: false,
        slaTargetHours: null,
      }),
    )
  })

  it('clears type SLA hours via clearSlaTargetHours', async () => {
    vi.mocked(api.updateDossierType).mockResolvedValue({
      ...sampleType,
      slaTargetHours: null,
    })
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="type-clear-sla"]').trigger('click')
    await flushPromises()
    expect(api.updateDossierType).toHaveBeenCalledWith('CLAIM', { clearSlaTargetHours: true })
  })

  it('saves tenant SLA compliance target', async () => {
    vi.mocked(slaApi.upsertSlaSettings).mockResolvedValue({
      tenantId: 't',
      complianceTargetPercent: 90,
      alertingEnabled: true,
      alertIntervalMinutes: 60,
      alertEmails: ['ops@example.com'],
      webhookIds: ['wh-1'],
      biExportEnabled: false,
      biIntervalHours: 24,
      biRetentionDays: 30,
      alertingEnabledAt: null,
      lastAlertScanAt: null,
      biEnabledAt: null,
      lastBiExportAt: null,
      updatedAt: '2026-01-01T00:00:00Z',
      updatedBy: 'admin',
    })
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    expect(wrapper.text()).toContain('Objectif SLA tenant')
    await wrapper.get('[data-testid="sla-target-percent"]').setValue('90')
    await wrapper.get('[data-testid="sla-alerting-enabled"]').setValue(true)
    await wrapper.get('[data-testid="sla-alert-emails"]').setValue('ops@example.com')
    await wrapper.get('[data-testid="sla-alert-webhooks"]').setValue(['wh-1'])
    await wrapper.get('[data-testid="sla-settings-form"]').trigger('submit.prevent')
    await flushPromises()
    expect(slaApi.upsertSlaSettings).toHaveBeenCalledWith({
      complianceTargetPercent: 90,
      alertingEnabled: true,
      alertIntervalMinutes: 60,
      alertEmails: ['ops@example.com'],
      webhookIds: ['wh-1'],
      biExportEnabled: false,
      biIntervalHours: 24,
      biRetentionDays: 30,
    })
  })

  it('saves tenant retention default', async () => {
    vi.mocked(retentionApi.upsertRetentionSettings).mockResolvedValue({
      tenantId: 't',
      defaultRetentionDays: 90,
      updatedAt: '2026-01-01T00:00:00Z',
      updatedBy: 'admin',
    })
    vi.mocked(retentionApi.getRetentionSettings)
      .mockRejectedValueOnce({
        response: { status: 404, data: { detail: 'not found', status: 404 } },
      })
      .mockResolvedValue({
        tenantId: 't',
        defaultRetentionDays: 90,
        updatedAt: '2026-01-01T00:00:00Z',
        updatedBy: 'admin',
      })
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="retention-default-days"]').setValue('90')
    await wrapper.find('form.admin-form').trigger('submit.prevent')
    await flushPromises()
    expect(retentionApi.upsertRetentionSettings).toHaveBeenCalledWith(90)
  })

  it('includes allowUnknownFields and fieldDefinitions from the editor on create', async () => {
    vi.mocked(api.createDossierType).mockResolvedValue({
      id: '2',
      tenantId: 't',
      code: 'NEW',
      label: 'New',
      workflowKey: 'wf2',
      active: true,
      allowUnknownFields: true,
      fieldDefinitions: [],
      retentionDays: null,
      retentionNever: false,
    })
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    const createForm = wrapper.get('[data-testid="type-create-form"]')
    const inputs = createForm.findAll('input')
    await inputs[0].setValue('NEW')
    await inputs[1].setValue('New')
    await inputs[2].setValue('wf2')
    await createForm.get('[data-testid="type-allow-unknown-fields"]').setValue(true)
    await createForm.get('[data-testid="field-def-add"]').trigger('click')
    await createForm.get('[data-testid="field-def-name"]').setValue('priority')
    await createForm.get('[data-testid="field-def-label"]').setValue('Priority')
    await createForm.trigger('submit.prevent')
    await flushPromises()
    expect(api.createDossierType).toHaveBeenCalledWith(
      expect.objectContaining({
        code: 'NEW',
        allowUnknownFields: true,
        fieldDefinitions: [
          expect.objectContaining({ name: 'priority', label: 'Priority', type: 'STRING' }),
        ],
      }),
    )
  })

  it('blocks create submission when the field editor has validation errors', async () => {
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    const createForm = wrapper.get('[data-testid="type-create-form"]')
    const inputs = createForm.findAll('input')
    await inputs[0].setValue('NEW2')
    await inputs[1].setValue('New2')
    await inputs[2].setValue('wf3')
    await createForm.get('[data-testid="field-def-add"]').trigger('click')
    // name left blank on purpose
    await createForm.trigger('submit.prevent')
    await flushPromises()
    expect(api.createDossierType).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('obligatoire')
  })

  it('opens the edit-fields panel prefilled with the existing schema', async () => {
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="type-edit-fields"]').trigger('click')
    expect(wrapper.find('[data-testid="type-edit-fields-panel"]').exists()).toBe(true)
    expect(api.getDossierType).not.toHaveBeenCalled()
  })

  it('saves the edited schema and refreshes the list', async () => {
    vi.mocked(api.updateDossierType).mockResolvedValue({ ...sampleType, allowUnknownFields: true })
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="type-edit-fields"]').trigger('click')
    await wrapper.get('[data-testid="type-edit-fields-panel"] [data-testid="type-allow-unknown-fields"]').setValue(true)
    await wrapper.get('[data-testid="type-edit-fields-save"]').trigger('click')
    await flushPromises()
    expect(api.updateDossierType).toHaveBeenCalledWith(
      'CLAIM',
      expect.objectContaining({ allowUnknownFields: true, fieldDefinitions: [] }),
    )
    expect(wrapper.find('[data-testid="type-edit-fields-panel"]').exists()).toBe(false)
  })

  /** TODO §106 — types de pièces : prérempli, enregistré avec le schéma, clé invalide bloquée avant l'envoi. */
  it('edits the piece types of a type and blocks an invalid key', async () => {
    vi.mocked(api.listDossierTypes).mockResolvedValue(
      asPage([{ ...sampleType, pieceTypes: [{ key: 'preuve', label: 'Preuve', sensitive: false }] }]),
    )
    vi.mocked(api.updateDossierType).mockResolvedValue(sampleType)
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="type-edit-fields"]').trigger('click')
    const panel = '[data-testid="type-edit-fields-panel"] '
    expect((wrapper.get(panel + '[data-testid="piece-type-key-0"]').element as HTMLInputElement).value).toBe('preuve')

    await wrapper.get(panel + '[data-testid="piece-type-add"]').trigger('click')
    await wrapper.get(panel + '[data-testid="piece-type-key-1"]').setValue('Identite')
    await wrapper.get(panel + '[data-testid="piece-type-label-1"]').setValue('Identité')
    await wrapper.get('[data-testid="type-edit-fields-save"]').trigger('click')
    await flushPromises()
    expect(api.updateDossierType).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('Clé de type de pièce invalide « Identite »')

    await wrapper.get(panel + '[data-testid="piece-type-key-1"]').setValue('identite')
    await wrapper.get(panel + '[data-testid="piece-type-sensitive-1"]').setValue(true)
    await wrapper.get('[data-testid="type-edit-fields-save"]').trigger('click')
    await flushPromises()
    expect(api.updateDossierType).toHaveBeenCalledWith(
      'CLAIM',
      expect.objectContaining({
        pieceTypes: [
          { key: 'preuve', label: 'Preuve', sensitive: false },
          { key: 'identite', label: 'Identité', sensitive: true },
        ],
      }),
    )
  })

  it('shows the duplicate values when the server refuses the schema (409)', async () => {
    vi.mocked(api.updateDossierType).mockRejectedValue({
      response: {
        status: 409,
        data: {
          detail: 'Cette modification rend 0 dossier(s) existant(s) incompatible(s) avec le nouveau schéma ; 1 valeur(s) d\'un champ unique sont partagées par des dossiers en cours',
          duplicates: [{ field: 'plaque', value: '1ABC123', references: ['DOS-1', 'DOS-2'] }],
        },
      },
    })
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="type-edit-fields"]').trigger('click')
    await wrapper.get('[data-testid="type-edit-fields-save"]').trigger('click')
    await flushPromises()
    const text = wrapper.get('[data-testid="type-edit-fields-panel"]').text()
    expect(text).toContain('incompatible')
    expect(text).toContain('plaque = 1ABC123 : DOS-1, DOS-2')
  })

  it('keeps a multiline duplicate value in one item and caps the references (TODO §102)', async () => {
    const references = Array.from({ length: 25 }, (_, index) => `D${String(index).padStart(2, '0')}`)
    vi.mocked(api.updateDossierType).mockRejectedValue({
      response: {
        status: 409,
        data: {
          detail: 'schéma incompatible',
          duplicates: [{ field: 'plaque', value: 'AB\nCD<script>', references, referenceCount: 25 }],
        },
      },
    })
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="type-edit-fields"]').trigger('click')
    await wrapper.get('[data-testid="type-edit-fields-save"]').trigger('click')
    await flushPromises()
    const panel = wrapper.get('[data-testid="type-edit-fields-panel"]')
    expect(panel.get('[data-testid="schema-detail"]').text()).toBe('schéma incompatible')
    const items = panel.findAll('[data-testid="schema-duplicate"]')
    expect(items).toHaveLength(1)
    expect(items[0].text()).toContain('AB')
    expect(items[0].text()).toContain('CD<script>')
    expect(items[0].element.querySelector('script')).toBeNull()
    expect(items[0].text()).toContain('D00')
    expect(items[0].text()).toContain('D19')
    expect(items[0].text()).not.toContain('D24')
    expect(items[0].text()).toContain('25')
  })

  it('blocks the save when the edited schema has validation errors', async () => {
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="type-edit-fields"]').trigger('click')
    await wrapper.get('[data-testid="type-edit-fields-panel"] [data-testid="field-def-add"]').trigger('click')
    // name left blank on purpose
    await wrapper.get('[data-testid="type-edit-fields-save"]').trigger('click')
    await flushPromises()
    expect(api.updateDossierType).not.toHaveBeenCalled()
    expect(wrapper.text()).toContain('obligatoire')
    expect(wrapper.find('[data-testid="type-edit-fields-panel"]').exists()).toBe(true)
  })

  it('shows the 409 error and keeps the edit panel open on incompatible schema', async () => {
    vi.mocked(api.updateDossierType).mockRejectedValue({
      response: {
        status: 409,
        data: {
          status: 409,
          title: 'Dossier type schema incompatible',
          detail: 'Cette modification rend 1 dossier(s) existant(s) incompatible(s) avec le nouveau schéma (ex. DOS-1)',
        },
      },
    })
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="type-edit-fields"]').trigger('click')
    await wrapper.get('[data-testid="type-edit-fields-save"]').trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('incompatible')
    expect(wrapper.find('[data-testid="type-edit-fields-panel"]').exists()).toBe(true)
  })

  it('saves documentTemplateKeys checked in the edit panel (TODO §52)', async () => {
    vi.mocked(api.updateDossierType).mockResolvedValue({
      ...sampleType,
      documentTemplateKeys: ['invoice'],
    })
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="type-edit-fields"]').trigger('click')
    await flushPromises()
    await wrapper
      .get('[data-testid="type-edit-fields-panel"] [data-testid="document-template-key-invoice"]')
      .setValue(true)
    await wrapper.get('[data-testid="type-edit-fields-save"]').trigger('click')
    await flushPromises()
    expect(api.updateDossierType).toHaveBeenCalledWith(
      'CLAIM',
      expect.objectContaining({ documentTemplateKeys: ['invoice'] }),
    )
  })

  it('cancels the edit panel without calling the API', async () => {
    const { wrapper } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="type-edit-fields"]').trigger('click')
    await wrapper.get('[data-testid="type-edit-fields-cancel"]').trigger('click')
    expect(wrapper.find('[data-testid="type-edit-fields-panel"]').exists()).toBe(false)
    expect(api.updateDossierType).not.toHaveBeenCalled()
  })

  it('updates page query when clicking next', async () => {
    vi.mocked(api.listDossierTypes).mockResolvedValue(
      asPage([sampleType], { page: 0, size: 20, totalElements: 40, totalPages: 2 }),
    )
    const { wrapper, router } = await mountView(DossierTypesAdminView)
    await flushPromises()
    await wrapper.get('[data-testid="admin-pager-next"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.query.page).toBe('1')
  })
})

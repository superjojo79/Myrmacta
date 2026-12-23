import { beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import CreateDossierView from './CreateDossierView.vue'
import { routes } from '@/app/routes'
import * as typesApi from '@/api/dossierTypes'
import * as dossiersApi from '@/api/dossiers'

vi.mock('@/api/dossierTypes')
vi.mock('@/api/dossiers')
vi.mock('@/api/workflows')
vi.mock('@/api/tasks')
vi.mock('@/api/elements')

describe('CreateDossierView', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.resetAllMocks()
    vi.mocked(typesApi.listAllDossierTypes).mockResolvedValue([
      {
        id: 't1',
        tenantId: 't',
        code: 'CLAIM',
        label: 'Sinistre',
        workflowKey: 'wf',
        active: true,
        allowUnknownFields: false,
        fieldDefinitions: [
          {
            name: 'priority',
            label: 'Priority',
            type: 'STRING',
            required: true,
            defaultValue: 'NORMAL',
          },
        ],
      },
    ])
  })

  it('creates dossier and navigates', async () => {
    vi.mocked(dossiersApi.createDossier).mockResolvedValue({
      id: 'd1',
      tenantId: 't',
      reference: 'DOS-1',
      dossierTypeCode: 'CLAIM',
      label: 'Claim',
      status: 'DRAFT',
      fields: {},
      currentWorkflowLinkId: null,
      version: 0,
      createdBy: 'u',
      createdAt: '',
      updatedBy: 'u',
      updatedAt: '',
      closedBy: null,
      closedAt: null,
      canEdit: true,
    })
    const router = createRouter({ history: createMemoryHistory(), routes })
    const push = vi.spyOn(router, 'push')
    await router.push('/dossiers/new')
    await router.isReady()
    const wrapper = mount(CreateDossierView, { global: { plugins: [router] } })
    await flushPromises()
    await wrapper.get('#dossier-label').setValue('Claim')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    expect(dossiersApi.createDossier).toHaveBeenCalled()
    expect(push).toHaveBeenCalledWith('/dossiers/d1')
  })

  it('sends only the fields of the type chosen last, never a default of the type shown before', async () => {
    // Démo, capsule C1 (#58) : passer de « Courrier » à « Arrivée » envoyait encore `canal` → 400 « Unknown field ».
    vi.mocked(typesApi.listAllDossierTypes).mockResolvedValue([
      { id: 't1', tenantId: 't', code: 'MAIL', label: 'Courrier', workflowKey: 'wf', active: true, allowUnknownFields: false,
        fieldDefinitions: [{ name: 'canal', label: 'Canal', type: 'STRING', required: true, defaultValue: 'EMAIL' }] },
      { id: 't2', tenantId: 't', code: 'HIRE', label: 'Arrivée', workflowKey: 'wf', active: true, allowUnknownFields: false,
        fieldDefinitions: [{ name: 'nom', label: 'Nom', type: 'STRING', required: false }] },
    ])
    vi.mocked(dossiersApi.createDossier).mockRejectedValue(new Error('stop after the call'))
    const router = createRouter({ history: createMemoryHistory(), routes })
    await router.push('/dossiers/new')
    await router.isReady()
    const wrapper = mount(CreateDossierView, { global: { plugins: [router] } })
    await flushPromises()
    await wrapper.get('select').setValue('HIRE')
    await flushPromises()
    await wrapper.get('#dossier-label').setValue('Arrivée')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const sent = vi.mocked(dossiersApi.createDossier).mock.calls[0]![0] as { dossierTypeCode: string; fields: Record<string, unknown> }
    expect(sent.dossierTypeCode).toBe('HIRE')
    expect(sent.fields).not.toHaveProperty('canal')
  })

  it('shows a UNIQUE refusal under the field', async () => {
    vi.mocked(dossiersApi.createDossier).mockRejectedValue({
      response: {
        status: 400,
        data: {
          title: 'Dossier field validation failed',
          detail: 'plaque UNIQUE Value already used by dossier DOS-9',
          errors: [
            { field: 'priority', code: 'UNIQUE', message: 'Value already used by dossier DOS-9', reference: 'DOS-9' },
            { field: 'priority', code: 'REQUIRED', message: 'Field is required', reference: null },
          ],
        },
      },
    })
    const router = createRouter({ history: createMemoryHistory(), routes })
    await router.push('/dossiers/new')
    await router.isReady()
    const wrapper = mount(CreateDossierView, { global: { plugins: [router] } })
    await flushPromises()
    await wrapper.get('#dossier-label').setValue('Claim')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const alert = wrapper.get('[data-testid="field-error"]')
    expect(alert.text()).toContain('Déjà utilisé par le dossier DOS-9')
    expect(alert.text()).toContain('Field is required')
    expect(wrapper.text()).not.toContain('Value already used')
    expect(wrapper.find('.create-dossier__error').exists()).toBe(false)
  })

  it('keeps a detail-only error in the banner when the body has no errors[]', async () => {
    vi.mocked(dossiersApi.createDossier).mockRejectedValue({
      response: {
        status: 400,
        data: {
          title: 'Dossier type inactive',
          detail: 'Dossier type is inactive',
        },
      },
    })
    const router = createRouter({ history: createMemoryHistory(), routes })
    await router.push('/dossiers/new')
    await router.isReady()
    const wrapper = mount(CreateDossierView, { global: { plugins: [router] } })
    await flushPromises()
    await wrapper.get('#dossier-label').setValue('Claim')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    const banner = wrapper.get('.create-dossier__error')
    expect(banner.attributes('role')).toBe('alert')
    expect(banner.text()).toContain('Dossier type is inactive')
    expect(wrapper.find('[data-testid="field-error"]').exists()).toBe(false)
  })

  it('keeps a UNIQUE error for a field hidden by a visibility rule in the banner (TODO §102)', async () => {
    vi.useFakeTimers()
    try {
      vi.mocked(typesApi.listAllDossierTypes).mockResolvedValue([
        {
          id: 't1',
          tenantId: 't',
          code: 'CLAIM',
          label: 'Sinistre',
          workflowKey: 'wf',
          active: true,
          allowUnknownFields: false,
          fieldDefinitions: [
            { name: 'priority', label: 'Priority', type: 'STRING', required: false },
            {
              name: 'siret',
              label: 'SIRET',
              type: 'STRING',
              required: false,
              visibleWhen: "dossier.fields.priority = 'FR'",
            },
          ],
        },
      ])
      vi.mocked(typesApi.evaluateFieldRules).mockResolvedValue({
        computed: {},
        hidden: ['siret'],
        requiredByRule: [],
        errors: [],
      })
      vi.mocked(dossiersApi.createDossier).mockRejectedValue({
        response: {
          status: 400,
          data: {
            detail: 'siret UNIQUE Value already used by dossier DOS-9',
            errors: [
              {
                field: 'siret',
                code: 'UNIQUE',
                message: 'Value already used by dossier DOS-9 SECRET-PLAQUE',
                reference: 'DOS-9',
              },
            ],
          },
        },
      })
      const router = createRouter({ history: createMemoryHistory(), routes })
      await router.push('/dossiers/new')
      await router.isReady()
      const wrapper = mount(CreateDossierView, { global: { plugins: [router] } })
      await flushPromises()
      await vi.advanceTimersByTimeAsync(350)
      await flushPromises()
      await wrapper.get('#dossier-label').setValue('Claim')
      await wrapper.get('form').trigger('submit.prevent')
      await flushPromises()

      expect(wrapper.find('[data-testid="field-error"]').exists()).toBe(false)
      const banner = wrapper.get('.create-dossier__error')
      expect(banner.text()).toContain('SIRET')
      expect(banner.text()).toContain('Déjà utilisé par le dossier DOS-9')
      expect(wrapper.text()).not.toContain('SECRET-PLAQUE')
      expect(wrapper.text()).not.toContain('Value already used')
    } finally {
      vi.useRealTimers()
    }
  })

  const created = {
    id: 'd9', tenantId: 't', reference: 'DOS-9', dossierTypeCode: 'CLAIM', label: 'Essai', status: 'DRAFT' as const, fields: {},
    currentWorkflowLinkId: null, version: 3, createdBy: 'u', createdAt: '', updatedBy: 'u', updatedAt: '', closedBy: null,
    closedAt: null, canEdit: true,
  }

  async function submitFrom(url: string) {
    vi.mocked(dossiersApi.createDossier).mockResolvedValue(created)
    const router = createRouter({ history: createMemoryHistory(), routes })
    await router.push(url)
    await router.isReady()
    const push = vi.spyOn(router, 'push')
    const wrapper = mount(CreateDossierView, { global: { plugins: [router] } })
    await flushPromises()
    await wrapper.get('#dossier-label').setValue('Essai')
    await wrapper.get('form').trigger('submit.prevent')
    await flushPromises()
    return { wrapper, push }
  }

  it('§187 : un dossier d’essai est ouvert puis son workflow démarré', async () => {
    const { wrapper, push } = await submitFrom('/dossiers/new?type=CLAIM&trial=1')
    expect(wrapper.find('[data-testid="trial-hint"]').exists()).toBe(true)
    expect(dossiersApi.updateDossierStatus).toHaveBeenCalledWith('d9', 'OUVERT', 3)
    expect(dossiersApi.startDossierWorkflow).toHaveBeenCalledWith('d9', 'wf', {}, expect.any(String))
    expect(push).toHaveBeenCalledWith('/dossiers/d9')
  })

  it('§187 : un démarrage refusé montre le dossier créé et ne permet pas d’en créer un second', async () => {
    vi.mocked(dossiersApi.startDossierWorkflow).mockRejectedValue({
      isAxiosError: true, response: { status: 409, data: { detail: 'statut non autorisé' } },
    })
    const { wrapper, push } = await submitFrom('/dossiers/new?type=CLAIM&trial=1')
    expect(wrapper.get('.create-dossier__error').text()).toContain('statut non autorisé')
    expect(wrapper.get('[data-testid="trial-open"]').attributes('href')).toBe('/dossiers/d9')
    expect(wrapper.get('button[type="submit"]').attributes('disabled')).toBeDefined()
    expect(push).not.toHaveBeenCalled()
  })

  it('§187 : hors essai, la création ne démarre rien', async () => {
    await submitFrom('/dossiers/new?type=CLAIM')
    expect(dossiersApi.updateDossierStatus).not.toHaveBeenCalled()
    expect(dossiersApi.startDossierWorkflow).not.toHaveBeenCalled()
  })
})

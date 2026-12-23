import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import DossierTypeReadinessView from './DossierTypeReadinessView.vue'
import * as api from '@/api/dossierTypes'
import { routes } from '@/app/routes'

vi.mock('@/api/dossierTypes')

const report: api.DossierTypeReadiness = {
  dossierTypeCode: 'CLAIM',
  workflowKey: 'wf',
  ready: false,
  findings: [
    { check: 'GROUP_MISSING', severity: 'BLOCKER', stepId: 't1', stepName: 'Traiter', value: 'RH', source: 'userGroups' },
    { check: 'STEP_WITHOUT_ASSIGNEE', severity: 'WARNING', stepId: 't2', stepName: 'Relire', value: null, source: null },
  ],
}

async function open(path = '/admin/dossier-types/CLAIM/readiness') {
  const router = createRouter({ history: createMemoryHistory(), routes })
  router.push(path)
  await router.isReady()
  const wrapper = mount(DossierTypeReadinessView, { global: { plugins: [router] } })
  await flushPromises()
  return { wrapper, router }
}

describe('DossierTypeReadinessView', () => {
  beforeEach(() => vi.resetAllMocks())

  it('lists what blocks, names the step and links to the screen that fixes it', async () => {
    vi.mocked(api.getDossierTypeReadiness).mockResolvedValue(report)

    const { wrapper } = await open()

    expect(api.getDossierTypeReadiness).toHaveBeenCalledWith('CLAIM')
    expect(wrapper.find('[data-testid="readiness-status"]').text()).toContain('pas en service')
    const rows = wrapper.findAll('[data-testid="readiness-finding"]')
    expect(rows).toHaveLength(2)
    expect(rows[0]!.text()).toContain('Blocage')
    expect(rows[0]!.text()).toContain('Le groupe RH n’existe pas.')
    expect(rows[0]!.text()).toContain('Traiter')
    expect(rows[0]!.find('a').attributes('href')).toBe('/admin/user-groups')
    expect(rows[1]!.text()).toContain('Avertissement')
    expect(rows[1]!.find('a').attributes('href')).toBe('/admin/bpmn-editor?processDefinitionKey=wf')
  })

  it('says when nothing blocks and reads the report again on demand', async () => {
    vi.mocked(api.getDossierTypeReadiness).mockResolvedValue({ ...report, ready: true, findings: [] })

    const { wrapper } = await open()

    expect(wrapper.find('[data-testid="readiness-status"]').text()).toContain('Rien ne bloque')
    expect(wrapper.find('table').exists()).toBe(false)
    await wrapper.find('[data-testid="readiness-reload"]').trigger('click')
    await flushPromises()
    expect(api.getDossierTypeReadiness).toHaveBeenCalledTimes(2)
  })

  it('shows the error of the server', async () => {
    vi.mocked(api.getDossierTypeReadiness).mockRejectedValue(new Error('boom'))

    const { wrapper } = await open()

    expect(wrapper.find('[role="alert"]').exists()).toBe(true)
    expect(wrapper.find('[data-testid="readiness-status"]').exists()).toBe(false)
  })
})

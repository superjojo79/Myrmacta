import { flushPromises, mount } from '@vue/test-utils'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import * as dossierTypes from '@/api/dossierTypes'
import * as userGroups from '@/api/userGroups'
import { i18n } from '@/i18n'
import DossierTypeGroupAccess from './DossierTypeGroupAccess.vue'

vi.mock('@/api/dossierTypes')
vi.mock('@/api/userGroups')

const types = [{ code: 'SINISTRE', label: 'Sinistre' }]

async function mounted() {
  const wrapper = mount(DossierTypeGroupAccess, { props: { types }, global: { plugins: [i18n] } })
  await flushPromises()
  return wrapper
}

describe('DossierTypeGroupAccess', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(userGroups.listUserGroupOptions).mockResolvedValue([{ code: 'RH', label: 'Ressources humaines' }])
    vi.mocked(dossierTypes.listDossierTypeGroupAccess).mockResolvedValue([{ groupCode: 'RH', permission: 'EDIT' }])
  })

  it('shows the groups that have access to the chosen type and removes one', async () => {
    const wrapper = await mounted()
    await wrapper.get('[data-testid="group-acl-type"]').setValue('SINISTRE')
    await flushPromises()

    expect(wrapper.get('[data-testid="group-acl-list"]').text()).toContain('Ressources humaines')
    await wrapper.get('[data-testid="group-acl-remove"]').trigger('click')
    await flushPromises()

    expect(dossierTypes.revokeDossierTypeGroupAccess).toHaveBeenCalledWith('SINISTRE', 'RH')
  })

  it('grants the chosen group and reloads the list', async () => {
    const wrapper = await mounted()
    await wrapper.get('[data-testid="group-acl-type"]').setValue('SINISTRE')
    await wrapper.get('[data-testid="group-acl-group"]').setValue('RH')
    await wrapper.get('[data-testid="group-acl-permission"]').setValue('EDIT')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(dossierTypes.grantDossierTypeGroupAccess).toHaveBeenCalledWith('SINISTRE', 'RH', 'EDIT')
    expect(dossierTypes.listDossierTypeGroupAccess).toHaveBeenCalledTimes(2)
  })

  it('says when an operation fails', async () => {
    vi.mocked(dossierTypes.grantDossierTypeGroupAccess).mockRejectedValue(new Error('boom'))
    const wrapper = await mounted()
    await wrapper.get('[data-testid="group-acl-type"]').setValue('SINISTRE')
    await wrapper.get('[data-testid="group-acl-group"]').setValue('RH')
    await wrapper.get('form').trigger('submit')
    await flushPromises()

    expect(wrapper.find('[role="alert"]').exists()).toBe(true)
  })
})

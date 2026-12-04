import { describe, expect, it } from 'vitest'
import { defineComponent } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { useAdminListQuery } from './useAdminListQuery'

const Probe = defineComponent({
  setup() {
    return useAdminListQuery()
  },
  template: '<div>{{ page }}-{{ size }}</div>',
})

async function setup(url: string) {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/', component: Probe }] })
  await router.push(url)
  await router.isReady()
  const wrapper = mount(Probe, { global: { plugins: [router] } })
  await flushPromises()
  const vm = wrapper.vm as unknown as { page: number; size: number }
  return { router, wrapper, vm }
}

describe('useAdminListQuery : lecture de la route', () => {
  it.each([
    ['/', '0-20'],
    ['/?page=0&size=1', '0-1'],
    ['/?page=3&size=100', '3-100'],
    ['/?page=-1', '0-20'],
    ['/?page=abc', '0-20'],
    ['/?size=0', '0-20'],
    ['/?size=101', '0-20'],
    ['/?size=abc', '0-20'],
    ['/?size=-5', '0-20'],
    ['/?page=1&page=2', '0-20'],
    ['/?size=7&size=8', '0-20'],
  ])('%s donne %s', async (url, text) => {
    const { wrapper } = await setup(url)
    expect(wrapper.text()).toBe(text)
  })
})

describe('useAdminListQuery : écriture dans la route', () => {
  it('suit les changements de la route', async () => {
    const { router, wrapper } = await setup('/')
    await router.push('/?page=4&size=50')
    await flushPromises()
    expect(wrapper.text()).toBe('4-50')
    await router.push('/')
    await flushPromises()
    expect(wrapper.text()).toBe('0-20')
  })

  it('écrit page et taille seulement quand elles diffèrent des valeurs par défaut', async () => {
    const { router, vm } = await setup('/')
    vm.page = 2
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ page: '2' })
    vm.size = 50
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ page: '2', size: '50' })
    vm.page = 0
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({ size: '50' })
    vm.size = 20
    await flushPromises()
    expect(router.currentRoute.value.query).toEqual({})
  })

  it('ne navigue pas quand la route porte déjà ces valeurs', async () => {
    const { router, vm } = await setup('/?page=2&size=50')
    const replace = router.replace.bind(router)
    let calls = 0
    router.replace = ((...args: Parameters<typeof router.replace>) => {
      calls += 1
      return replace(...args)
    }) as typeof router.replace
    vm.page = 2
    vm.size = 50
    await flushPromises()
    expect(calls).toBe(0)
    vm.size = 20
    await flushPromises()
    expect(calls).toBe(1)
    // page seule différente
    vm.page = 5
    await flushPromises()
    expect(calls).toBe(2)
    expect(router.currentRoute.value.query).toEqual({ page: '5' })
    // taille seule différente
    vm.size = 10
    await flushPromises()
    expect(calls).toBe(3)
    expect(router.currentRoute.value.query).toEqual({ page: '5', size: '10' })
  })
})

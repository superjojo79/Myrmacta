import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ReferenceSelect from './ReferenceSelect.vue'

const options = [
  { value: 'a', label: 'Alpha' },
  { value: 'b', label: 'Beta' },
]

function labels(wrapper: ReturnType<typeof mount>) {
  return wrapper.findAll('option').map((o) => o.text())
}

describe('ReferenceSelect', () => {
  it('propose la liste et émet le choix', async () => {
    const wrapper = mount(ReferenceSelect, { props: { modelValue: '', options, placeholder: 'Choisir', testid: 'ref' } })
    expect(labels(wrapper)).toEqual(['Choisir', 'Alpha', 'Beta'])
    await wrapper.get('[data-testid="ref"]').setValue('b')
    expect(wrapper.emitted('update:modelValue')).toEqual([['b']])
  })

  it('retombe en saisie libre sans liste', async () => {
    for (const none of [null, []]) {
      const wrapper = mount(ReferenceSelect, { props: { modelValue: 'x', options: none, testid: 'ref' } })
      expect(wrapper.find('select').exists()).toBe(false)
      expect(wrapper.find('[data-testid="ref-list"]').exists()).toBe(false)
      await wrapper.get('input').setValue('y')
      await wrapper.get('input').trigger('keyup.enter')
      expect(wrapper.emitted('update:modelValue')).toEqual([['y']])
      expect(wrapper.emitted('enter')).toHaveLength(1)
    }
  })

  it('garde visible une valeur absente de la liste', () => {
    const wrapper = mount(ReferenceSelect, { props: { modelValue: 'disparu', options } })
    expect(wrapper.get('select').element.value).toBe('disparu')
    expect(labels(wrapper)[1]).toContain('disparu')
  })

  it('permet une autre valeur quand on l’autorise, puis le retour à la liste', async () => {
    const wrapper = mount(ReferenceSelect, { props: { modelValue: 'a', options, allowCustom: true, testid: 'ref' } })
    const custom = wrapper.findAll('option').at(-1)!.element.value
    await wrapper.get('select').setValue(custom)
    expect(wrapper.emitted('update:modelValue')).toEqual([['']])
    await wrapper.get('input').setValue('libre')
    await wrapper.get('[data-testid="ref-list"]').trigger('click')
    expect(wrapper.emitted('update:modelValue')).toEqual([[''], ['libre'], ['']])
    expect(wrapper.find('select').exists()).toBe(true)
  })
})

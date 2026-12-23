<script setup lang="ts">
import { nextTick } from 'vue'
import { useI18n } from 'vue-i18n'
import { insertAt } from '@/components/parcours/fieldMapping'
import type { SuggestionGroup } from './suggestions'

/** Menu « Insérer… » : ajoute le texte choisi au curseur du champ `target`, puis y replace le curseur. */
const props = withDefaults(
  defineProps<{
    modelValue: string | undefined
    groups: SuggestionGroup[]
    target: () => HTMLInputElement | HTMLTextAreaElement | null
    label?: string
    testid?: string
    /** Insère le texte exact, sans espaces ajoutés autour (gabarits : le texte rendu les garderait). */
    exact?: boolean
  }>(),
  { label: undefined, testid: undefined, exact: false },
)
const emit = defineEmits<{ 'update:modelValue': [value: string] }>()
const { t } = useI18n()

function insert(event: Event) {
  const select = event.target as HTMLSelectElement
  const snippet = select.value
  select.value = ''
  if (!snippet) return
  const text = props.modelValue ?? ''
  const el = props.target()
  const start = el?.selectionStart ?? text.length
  const end = el?.selectionEnd ?? text.length
  const next = props.exact
    ? { text: text.slice(0, start) + snippet + text.slice(end), caret: start + snippet.length }
    : insertAt(text, start, end, snippet)
  emit('update:modelValue', next.text)
  void nextTick(() => {
    el?.focus()
    el?.setSelectionRange(next.caret, next.caret)
  })
}
</script>

<template>
  <select class="variable-insert" :aria-label="label ?? t('admin.parcours.expr.insert')" :data-testid="testid" @change="insert">
    <option value="">{{ label ?? t('admin.parcours.expr.insert') }}</option>
    <optgroup v-for="g in groups.filter((x) => x.items.length)" :key="g.label" :label="g.label">
      <option v-for="s in g.items" :key="s.value" :value="s.value">{{ s.label }}</option>
    </optgroup>
  </select>
</template>

<style scoped>
.variable-insert { max-width: 11rem; }
</style>

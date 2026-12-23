<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'

// Choix d'un identifiant existant dans une liste, au lieu de le saisir. Tant que la liste n'est pas
// disponible (chargement, droit manquant, rien à proposer), la saisie libre reste possible.
const props = defineProps<{
  modelValue: string | null | undefined
  options: ReadonlyArray<{ value: string; label: string }> | null
  /** Une valeur hors liste est légitime (objet créé plus tard, utilisateur jamais connecté…). */
  allowCustom?: boolean
  placeholder?: string
  required?: boolean
  disabled?: boolean
  ariaLabel?: string
  testid?: string
}>()
const emit = defineEmits<{ 'update:modelValue': [string]; enter: [] }>()
const { t } = useI18n()

const CUSTOM = '__custom__'
const custom = ref(false)
const value = computed(() => props.modelValue ?? '')
const listed = computed(() => !!props.options?.length)
const known = computed(() => !!props.options?.some((o) => o.value === value.value))

function choose(event: Event) {
  const chosen = (event.target as HTMLSelectElement).value
  custom.value = chosen === CUSTOM
  emit('update:modelValue', custom.value ? '' : chosen)
}

function backToList() {
  custom.value = false
  emit('update:modelValue', '')
}
</script>

<template>
  <span class="reference-select">
    <select
      v-if="listed && !custom"
      :value="value"
      :required="required"
      :disabled="disabled"
      :aria-label="ariaLabel ?? placeholder"
      :data-testid="testid"
      @change="choose"
    >
      <option value="">{{ placeholder }}</option>
      <option v-if="value && !known" :value="value">{{ t('common.reference.unknown', { value }) }}</option>
      <option v-for="o in options!" :key="o.value" :value="o.value">{{ o.label }}</option>
      <option v-if="allowCustom" :value="CUSTOM">{{ t('common.reference.custom') }}</option>
    </select>
    <template v-else>
      <input
        type="text"
        :value="value"
        :required="required"
        :disabled="disabled"
        :placeholder="placeholder"
        :aria-label="ariaLabel ?? placeholder"
        :data-testid="testid"
        @input="emit('update:modelValue', ($event.target as HTMLInputElement).value)"
        @keyup.enter="emit('enter')"
      />
      <button v-if="listed" type="button" :data-testid="testid && `${testid}-list`" @click="backToList">
        {{ t('common.reference.list') }}
      </button>
    </template>
  </span>
</template>

<style scoped>
.reference-select {
  display: inline-flex;
  gap: 0.25rem;
}
</style>

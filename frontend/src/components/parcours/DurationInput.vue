<script setup lang="ts">
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'

/**
 * #315 (lot 2) — durée d’un rappel ou d’une expiration : saisie en nombre + unité (minutes, heures, jours), avec le
 * repli ISO 8601 toujours visible et modifiable (durées composites comme PT1H30M, ou hors unités proposées).
 * Une valeur effacée disparaît du paramètre (`undefined`) : le champ redevient facultatif.
 */
const props = defineProps<{ modelValue: string | null | undefined; testid: string }>()
const emit = defineEmits<{ 'update:modelValue': [string | undefined] }>()

const { t } = useI18n()

type Unit = 'minutes' | 'hours' | 'days'
const UNITS: Unit[] = ['minutes', 'hours', 'days']
const toIso: Record<Unit, (amount: number) => string> = {
  minutes: (n) => `PT${n}M`,
  hours: (n) => `PT${n}H`,
  days: (n) => `P${n}D`,
}

/** Décompose une durée ISO simple (une seule composante, mêmes bornes que le compilateur) ; sinon `null`. */
function decompose(value: string | null | undefined): { amount: number; unit: Unit } | null {
  const found = /^(?:P(\d{1,3})D|PT(\d{1,4})H|PT(\d{1,4})M)$/.exec((value ?? '').trim())
  if (!found) return null
  if (found[1] != null) return { amount: Number(found[1]), unit: 'days' }
  if (found[2] != null) return { amount: Number(found[2]), unit: 'hours' }
  return { amount: Number(found[3]), unit: 'minutes' }
}

const decomposed = computed(() => decompose(props.modelValue))
/** Unité affichée : celle de la valeur simple, sinon la dernière choisie (avant la prochaine saisie du nombre). */
const lastUnit = ref<Unit>('hours')
const unit = computed<Unit>(() => decomposed.value?.unit ?? lastUnit.value)
const amount = computed(() => (decomposed.value && decomposed.value.amount > 0 ? String(decomposed.value.amount) : ''))

function amountChanged(event: Event) {
  const raw = (event.target as HTMLInputElement).value
  const parsed = Number(raw)
  if (!raw || !Number.isFinite(parsed) || parsed < 1) {
    emit('update:modelValue', undefined)
    return
  }
  emit('update:modelValue', toIso[unit.value](Math.floor(parsed)))
}

function unitChanged(event: Event) {
  const chosen = (event.target as HTMLSelectElement).value as Unit
  lastUnit.value = chosen
  // une valeur simple est convertie dans la nouvelle unité ; composite ou absente, seule l’unité est retenue
  if (decomposed.value) emit('update:modelValue', toIso[chosen](decomposed.value.amount))
}

/** Repli ISO : la valeur saisie passe telle quelle (le compilateur la contrôle) ; vide = plus de durée. */
function isoChanged(event: Event) {
  const raw = (event.target as HTMLInputElement).value.trim()
  emit('update:modelValue', raw || undefined)
}
</script>

<template>
  <span class="duration-input">
    <input
      class="duration-input__amount"
      type="number"
      min="1"
      step="1"
      :value="amount"
      :aria-label="t('admin.parcours.timers.durationAmount')"
      :data-testid="`${testid}-amount`"
      @input="amountChanged"
    />
    <select
      :value="unit"
      :aria-label="t('admin.parcours.timers.durationUnit')"
      :data-testid="`${testid}-unit`"
      @change="unitChanged"
    >
      <option v-for="u in UNITS" :key="u" :value="u">{{ t(`admin.parcours.timers.units.${u}`) }}</option>
    </select>
    <input
      class="duration-input__iso"
      :value="modelValue ?? ''"
      :aria-label="t('admin.parcours.timers.durationIso')"
      :data-testid="`${testid}-iso`"
      @input="isoChanged"
    />
  </span>
</template>

<style scoped>
.duration-input { display: inline-flex; gap: 0.4rem; align-items: center; }
.duration-input__amount { width: 5rem; }
.duration-input__iso { width: 8rem; }
</style>

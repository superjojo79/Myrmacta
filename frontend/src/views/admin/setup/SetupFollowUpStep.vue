<script setup lang="ts">
import { computed, ref, useTemplateRef, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { updateDossierType } from '@/api/dossierTypes'
import { toProblemDetail } from '@/api/http'
import type { DossierType } from '@/api/types'
import DeadlinePanel from '@/components/admin/DeadlinePanel.vue'

/** §189 — suivi d'un type : échéance, objectif SLA, durée de conservation, par les API existantes. */
const props = defineProps<{ type: DossierType }>()
const emit = defineEmits<{ saved: [DossierType]; next: [] }>()
const { t } = useI18n()

type Mode = 'inherit' | 'days' | 'never'
const initialMode: Mode = props.type.retentionNever ? 'never' : props.type.retentionDays != null ? 'days' : 'inherit'
const mode = ref<Mode>(initialMode)
const days = ref<number | string>(props.type.retentionDays ?? 365)
const sla = ref<number | string>(props.type.slaTargetHours ?? '')
const confirmed = ref(false)
const error = ref<string | null>(null)
const busy = ref(false)
const deadline = useTemplateRef<InstanceType<typeof DeadlinePanel>>('deadline')

const dateFields = computed(() => props.type.fieldDefinitions.filter((f) => f.type === 'DATE').map((f) => f.name))
const retentionChanged = computed(() =>
  mode.value !== initialMode || (mode.value === 'days' && Number(days.value) !== props.type.retentionDays))
/** Une conservation limitée efface des dossiers : elle se confirme. */
const erases = computed(() => retentionChanged.value && mode.value !== 'never')
// La confirmation vaut pour la durée affichée au moment où on la coche.
watch([mode, days], () => (confirmed.value = false))

function changes() {
  const payload: Parameters<typeof updateDossierType>[1] = {}
  if (retentionChanged.value) {
    payload.retentionDays = mode.value === 'days' ? Number(days.value) : null
    payload.retentionNever = mode.value === 'never'
  }
  const hours = sla.value === '' ? null : Number(sla.value)
  if (hours !== (props.type.slaTargetHours ?? null)) {
    if (hours === null) payload.clearSlaTargetHours = true
    else payload.slaTargetHours = hours
  }
  return payload
}

async function save() {
  error.value = null
  if (deadline.value?.dirty) {
    error.value = t('admin.setup.followUp.deadlineNotSaved')
    return
  }
  const payload = changes()
  busy.value = true
  try {
    if (Object.keys(payload).length) emit('saved', await updateDossierType(props.type.code, payload))
    emit('next')
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.setup.followUp.error')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div data-testid="setup-follow-up">
    <p>{{ t('admin.setup.followUp.help') }}</p>
    <p v-if="error" class="error" role="alert" data-testid="setup-error">{{ error }}</p>
    <DeadlinePanel ref="deadline" :type-code="type.code" :date-fields="dateFields" />
    <form @submit.prevent="save">
      <label>{{ t('admin.setup.followUp.sla') }}
        <input v-model="sla" type="number" min="1" step="1" data-testid="setup-sla" />
      </label>
      <label>{{ t('admin.setup.followUp.retention') }}
        <select v-model="mode" data-testid="setup-retention-mode">
          <option value="inherit">{{ t('admin.types.retentionInherit') }}</option>
          <option value="days">{{ t('admin.types.retentionDays') }}</option>
          <option value="never">{{ t('admin.types.retentionNever') }}</option>
        </select>
      </label>
      <label v-if="mode === 'days'">{{ t('admin.setup.followUp.days') }}
        <input v-model="days" type="number" min="1" step="1" required data-testid="setup-retention-days" />
      </label>
      <label v-if="erases" class="warn">
        <input v-model="confirmed" type="checkbox" data-testid="setup-retention-confirm" />
        {{ mode === 'days' ? t('admin.setup.followUp.confirmRetention', { days }) : t('admin.setup.followUp.confirmInherit') }}
      </label>
      <button type="submit" :disabled="busy || (erases && !confirmed)" data-testid="setup-next">
        {{ t('admin.setup.saveAndContinue') }}
      </button>
    </form>
  </div>
</template>

<style scoped>
.warn { color: #8a4b08; }
</style>

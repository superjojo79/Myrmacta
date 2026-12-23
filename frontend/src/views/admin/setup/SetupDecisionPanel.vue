<script setup lang="ts">
import { computed, onMounted, ref, useTemplateRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { RouterLink } from 'vue-router'
import { publishDraft } from '@/api/drafts'
import { toProblemDetail } from '@/api/http'
import type { TaskQuestionSchema } from '@/api/types'
import { getDeployedDmnXml, getDmnDraft, saveDmnDraft } from '@/api/workflows'
import VariableInsert from '@/components/expression/VariableInsert.vue'
import { formGroups, loadFormSchemas } from '@/components/expression/variables'
import DmnEditorCanvas from '@/components/workflow/DmnEditorCanvas.vue'
import { blankDecisionTable, freeDecisionKey, holdsOnly, isFilled, renamed } from './decisionTable'

/**
 * §189 — création sur place d'une table de décision. Elle est publiée ici, et non à la mise en service, parce que le
 * processus est refusé tant que sa table ne l'est pas ; une table neuve n'agit sur rien. Une table existante se modifie
 * dans l'éditeur DMN.
 */
const emit = defineEmits<{ created: [key: string] }>()
const { t } = useI18n()

const label = ref('')
const table = ref<{ key: string; xml: string } | null>(null)
const schemas = ref<TaskQuestionSchema[]>([])
const inputGroups = computed(() => formGroups(schemas.value))
const canvas = useTemplateRef<InstanceType<typeof DmnEditorCanvas>>('canvas')
const error = ref<string | null>(null)
const notice = ref<string | null>(null)
const busy = ref(false)
/** Horodatage du brouillon écrit par ce panneau : tout autre brouillon sous la même clé est à quelqu'un d'autre. */
let ownDraft: string | null = null

async function run(operation: () => Promise<void>) {
  error.value = null
  notice.value = null
  busy.value = true
  try {
    await operation()
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.setup.decisions.error')
  } finally {
    busy.value = false
  }
}

function start() {
  return run(async () => {
    const key = await freeDecisionKey(label.value)
    if (!key) {
      error.value = t('admin.setup.decisions.noKey')
      return
    }
    ownDraft = null
    table.value = { key, xml: blankDecisionTable(key, label.value.trim()) }
  })
}

async function addInputFor(choice: string) {
  const [schemaKey, name] = choice.split('\n')
  const field = schemas.value.find((s) => s.schemaKey === schemaKey)?.fieldDefinitions.find((f) => f.name === name)
  if (!field) return
  const typeRef = field.type === 'NUMBER' ? 'double' : field.type === 'BOOLEAN' ? 'boolean' : 'string'
  await canvas.value?.addInput(field.name, field.label || field.name, typeRef)
}

function publish() {
  const current = table.value
  if (!current) return
  return run(async () => {
    const xml = (await canvas.value?.saveXML()) ?? ''
    if (!holdsOnly(xml, current.key)) {
      error.value = t('admin.setup.decisions.otherKey', { key: current.key })
      return
    }
    if (!isFilled(xml)) {
      error.value = t('admin.setup.decisions.empty')
      return
    }
    // Relu au moment de publier : une table ou le brouillon d'un autre, parus entre-temps, ne doivent pas être écrasés.
    const [deployed, pending] = await Promise.all([getDeployedDmnXml(current.key), getDmnDraft(current.key)])
    if (deployed !== null || (pending && pending.updatedAt !== ownDraft)) {
      const key = await freeDecisionKey(label.value)
      if (key) {
        table.value = { key, xml: renamed(xml, current.key, key) }
        ownDraft = null
      }
      error.value = t('admin.setup.decisions.taken', { key: current.key })
      return
    }
    const draft = await saveDmnDraft(current.key, xml)
    ownDraft = draft.updatedAt
    await publishDraft('DMN', current.key, draft.updatedAt)
    notice.value = t('admin.setup.decisions.created', { key: current.key })
    table.value = null
    label.value = ''
    emit('created', current.key)
  })
}

onMounted(async () => {
  // Aide à la saisie : la table se remplit à la main si les formulaires ne se chargent pas.
  schemas.value = await loadFormSchemas().catch(() => [])
})
</script>

<template>
  <div data-testid="setup-decisions">
    <p>
      {{ t('admin.setup.decisions.help') }}
      <RouterLink to="/admin/dmn-editor">{{ t('admin.setup.decisions.editor') }}</RouterLink>
    </p>
    <p v-if="error" class="error" role="alert" data-testid="setup-error">{{ error }}</p>
    <p v-if="notice" role="status">{{ notice }}</p>
    <form v-if="!table" @submit.prevent="start">
      <label>{{ t('admin.setup.decisions.label') }}
        <input v-model="label" required maxlength="100" data-testid="setup-decision-label" />
      </label>
      <button type="submit" :disabled="busy" data-testid="setup-decision-start">{{ t('admin.setup.decisions.start') }}</button>
    </form>
    <template v-else>
      <VariableInsert v-if="inputGroups.length" model-value="" :groups="inputGroups" :target="() => null" exact
        testid="setup-decision-input" :label="t('admin.setup.decisions.addInput')" @update:model-value="addInputFor" />
      <DmnEditorCanvas ref="canvas" :dmn-xml="table.xml" />
      <button type="button" :disabled="busy" data-testid="setup-decision-publish" @click="publish">
        {{ t('admin.setup.decisions.publish') }}
      </button>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { RouterLink } from 'vue-router'
import { listDossierTypeGroupAccess } from '@/api/dossierTypes'
import { saveParcours, type ParcoursDefinition } from '@/api/parcours'
import { toProblemDetail } from '@/api/http'
import { createTaskQuestionSchema, listTaskQuestionSchemas } from '@/api/taskQuestionSchemas'
import { listAllPages } from '@/api/page'
import type { DossierType, FieldDefinition } from '@/api/types'
import FormDesigner from '@/components/dossier/FormDesigner.vue'
import { blankDefinition, cleanedDefinition } from '@/components/parcours/definition'
import ParcoursStepsEditor from '@/components/parcours/ParcoursStepsEditor.vue'
import { validateFieldDefinitions } from '@/dossier/validateFieldDefinitions'
import { camelFrom, firstFree } from './keys'
import SetupConnectionPanel from './SetupConnectionPanel.vue'
import SetupDecisionPanel from './SetupDecisionPanel.vue'
import SetupDocumentPanel from './SetupDocumentPanel.vue'
import SetupNotificationPanel from './SetupNotificationPanel.vue'
import { readProcess } from './useProcess'

/** §187 — étape 3 : les étapes, avec l'éditeur du concepteur de parcours et la création de formulaire sur place. */
const props = defineProps<{ type: DossierType }>()
const emit = defineEmits<{ next: []; unsaved: [boolean] }>()
const { t } = useI18n()

const definition = ref<ParcoursDefinition | null>(null)
const version = ref<number | null>(null)
/** Un parcours existant garde son libellé, réglé dans le concepteur. */
const parcoursLabel = ref(props.type.label)
const external = ref(false)
const editors = ref<string[]>([])
const formLabel = ref('')
const formFields = ref<FieldDefinition[]>([])
const editor = ref<InstanceType<typeof ParcoursStepsEditor> | null>(null)
const error = ref<string | null>(null)
const notice = ref<string | null>(null)
const busy = ref(false)
/** Les étapes telles que le serveur les connaît. */
const saved = ref('')
const snapshot = computed(() => (definition.value ? JSON.stringify(cleanedDefinition(definition.value)) : ''))
watch(() => snapshot.value !== saved.value, (unsaved) => emit('unsaved', unsaved))
/** Les panneaux de modèles ne sont montés qu'à l'ouverture : l'éditeur de document est lourd. */
const open = ref({ connection: false, document: false, notification: false, decision: false })

/** Une tâche confiée à personne, ou à un groupe sans droit de modification, ne pourra pas être traitée par lui. */
const unassigned = computed(() =>
  (definition.value?.steps ?? []).filter((s) => s.kind === 'QUESTION' && !editors.value.includes(s.params.candidateGroups ?? '')),
)

async function run(operation: () => Promise<void>, fallback: string) {
  error.value = null
  notice.value = null
  busy.value = true
  try {
    await operation()
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t(fallback)
  } finally {
    busy.value = false
  }
}

async function readAccess() {
  const access = await listDossierTypeGroupAccess(props.type.code)
  editors.value = access.filter((a) => a.permission === 'EDIT').map((a) => a.groupCode)
}

function load() {
  return run(async () => {
    await readAccess()
    const process = await readProcess(props.type.workflowKey)
    external.value = process.external
    if (process.external) return
    version.value = process.parcours?.version ?? null
    parcoursLabel.value = process.parcours?.label ?? props.type.label
    const loaded = process.parcours?.definition ?? { ...blankDefinition(), dossierTypeCode: props.type.code }
    saved.value = JSON.stringify(cleanedDefinition(loaded))
    definition.value = loaded
  }, 'admin.setup.steps.loadError')
}

onMounted(load)

// L'étape reste en mémoire d'un onglet à l'autre : au retour, on relit ce que les autres onglets ont pu changer.
let firstActivation = true
onActivated(() => {
  if (firstActivation) {
    firstActivation = false
  } else if (!definition.value) {
    load()
  } else {
    editor.value?.reload()
    run(readAccess, 'admin.setup.steps.loadError')
  }
})

function createForm() {
  const problems = validateFieldDefinitions(formFields.value)
  if (problems.length) {
    error.value = problems.join(' ')
    return
  }
  return run(async () => {
    const schemas = await listAllPages((page, size) => listTaskQuestionSchemas({ page, size }))
    const schemaKey = firstFree(camelFrom(formLabel.value) || 'formulaire', schemas.map((s) => s.schemaKey))
    await createTaskQuestionSchema({ schemaKey, label: formLabel.value.trim(), fieldDefinitions: formFields.value })
    const waiting = definition.value?.steps.find((s) => (s.kind === 'QUESTION' || s.kind === 'EXTERNAL') && !s.params.schemaKey)
    editor.value?.reload()
    if (waiting) waiting.params.schemaKey = schemaKey
    notice.value = t('admin.setup.steps.formCreated', { label: formLabel.value.trim() })
    formLabel.value = ''
    formFields.value = []
  }, 'admin.setup.steps.formError')
}

/** La connexion ou la table créée sur place remplit la première étape qui l'attend. */
function resourceCreated(kind: 'CONNECTOR' | 'DMN', value: string) {
  const param = kind === 'CONNECTOR' ? 'connectorInstanceId' : 'decisionTableReferenceKey'
  const waiting = definition.value?.steps.find((s) => s.kind === kind && !s.params[param])
  editor.value?.reload()
  if (waiting) waiting.params[param] = value
}

/** Le modèle créé sur place remplit la première étape qui l'attend. */
function templateCreated(kind: 'DOCUMENT' | 'NOTIFY', key: string, locale: string, variant: string) {
  const [param, prefix] = kind === 'DOCUMENT' ? ['documentType', 'document'] : ['notificationTemplate', 'notification']
  const waiting = definition.value?.steps.find((s) => s.kind === kind && !s.params[param])
  editor.value?.reload()
  if (waiting) {
    waiting.params[param] = key
    // Sans la langue et la variante, l'exécution ne retrouverait pas le modèle créé.
    for (const [name, value] of [[`${prefix}Locale`, locale], [`${prefix}Variant`, variant]]) {
      if (value) waiting.params[name] = value
      else delete waiting.params[name]
    }
    // Un gabarit part par e-mail seul et remplace l'objet et le message.
    if (kind === 'NOTIFY') {
      waiting.params.notificationChannels = 'EMAIL'
      delete waiting.params.notificationSubject
      delete waiting.params.notificationBody
    }
  }
}

function save() {
  const current = definition.value
  if (!current) return
  return run(async () => {
    const sent = cleanedDefinition(current)
    const stored = await saveParcours(props.type.workflowKey, parcoursLabel.value, sent, version.value)
    version.value = stored.version
    saved.value = JSON.stringify(sent)
    emit('next')
  }, 'admin.setup.steps.saveError')
}
</script>

<template>
  <div data-testid="setup-steps">
    <p v-if="error" class="error" role="alert" data-testid="setup-error">{{ error }}</p>
    <p v-if="notice" role="status">{{ notice }}</p>

    <template v-if="external">
      <p data-testid="setup-external">
        {{ t('admin.setup.steps.external') }}
        <RouterLink :to="{ path: '/admin/bpmn-editor', query: { processDefinitionKey: type.workflowKey } }">
          {{ t('admin.setup.steps.openEditor') }}
        </RouterLink>
      </p>
      <button type="button" data-testid="setup-next" @click="emit('next')">{{ t('admin.setup.continue') }}</button>
    </template>

    <template v-else-if="definition">
      <p>{{ t('admin.setup.steps.help') }}</p>
      <form @submit.prevent="save">
        <ParcoursStepsEditor ref="editor" v-model:definition="definition" :selected-type="type" :default-group="editors[0]" />
        <ul v-if="unassigned.length" class="warn" data-testid="setup-unassigned">
          <li v-for="step in unassigned" :key="step.id">{{ t('admin.setup.steps.unassigned', { step: step.label || step.id }) }}</li>
        </ul>
        <button type="submit" :disabled="busy || !definition.steps.length" data-testid="setup-next">
          {{ t('admin.setup.saveAndContinue') }}
        </button>
      </form>

      <details data-testid="setup-new-form">
        <summary>{{ t('admin.setup.steps.newForm') }}</summary>
        <form @submit.prevent="createForm">
          <label>{{ t('admin.setup.steps.formLabel') }} <input v-model="formLabel" required data-testid="setup-form-label" /></label>
          <FormDesigner v-model="formFields" mode="task" />
          <button type="submit" :disabled="busy" data-testid="setup-form-create">{{ t('admin.setup.steps.formCreate') }}</button>
        </form>
      </details>
      <details data-testid="setup-new-connection" @toggle="open.connection = ($event.target as HTMLDetailsElement).open">
        <summary>{{ t('admin.setup.connections.create') }}</summary>
        <SetupConnectionPanel v-if="open.connection" :type="type" @created="(id) => resourceCreated('CONNECTOR', id)" />
      </details>
      <details data-testid="setup-new-decision" @toggle="open.decision = ($event.target as HTMLDetailsElement).open">
        <summary>{{ t('admin.setup.decisions.create') }}</summary>
        <SetupDecisionPanel v-if="open.decision" @created="(key) => resourceCreated('DMN', key)" />
      </details>
      <details data-testid="setup-new-document" @toggle="open.document = ($event.target as HTMLDetailsElement).open">
        <summary>{{ t('admin.setup.documents.create') }}</summary>
        <SetupDocumentPanel v-if="open.document" :type="type" @created="(...args) => templateCreated('DOCUMENT', ...args)" />
      </details>
      <details data-testid="setup-new-notification" @toggle="open.notification = ($event.target as HTMLDetailsElement).open">
        <summary>{{ t('admin.setup.notifications.create') }}</summary>
        <SetupNotificationPanel v-if="open.notification" :type="type" @created="(...args) => templateCreated('NOTIFY', ...args)" />
      </details>
    </template>
  </div>
</template>

<style scoped>
.warn { color: #8a4b08; }
</style>

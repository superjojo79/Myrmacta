<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { labelOr } from '@/i18n'
import type { Operator, ParcoursDefinition, ParcoursStep, StepKind } from '@/api/parcours'
import { resolveValueSource } from '@/components/workflow/bpmn-blocks/valueSourceResolver'
import type { ValueOption } from '@/components/workflow/bpmn-blocks/types'
import { listTaskQuestionSchemas } from '@/api/taskQuestionSchemas'
import { listDocumentTemplates } from '@/api/admin'
import { listAllPages } from '@/api/page'
import { listNotificationTemplates, type NotificationTemplate } from '@/api/notificationTemplates'
import type { DocumentTemplate, DossierType, FieldDefinition } from '@/api/types'
import ReferenceSelect from '@/components/common/ReferenceSelect.vue'
import ExpressionInput from '@/components/parcours/ExpressionInput.vue'
import FieldMappingEditor from '@/components/parcours/FieldMappingEditor.vue'
import { languageGroups, type SuggestionGroup } from '@/components/expression/suggestions'
import { loadDecisionOutputs } from '@/components/expression/variables'
import { DOSSIER_STATUSES } from './definition'

/**
 * Étapes d'un parcours : partagées entre le concepteur de parcours (§88) et l'assistant de mise en service (§187).
 * {@code defaultGroup} préremplit le groupe d'une nouvelle étape.
 */
const props = defineProps<{ selectedType: DossierType | null; defaultGroup?: string | null }>()
const definition = defineModel<ParcoursDefinition>('definition', { required: true })

interface ParamSpec {
  name: string
  /** Source de valeurs du catalogue des briques (liste déroulante) ; sinon saisie libre. */
  source?: string
  multiline?: boolean
  optional?: boolean
}

const KINDS: Record<StepKind, { params: ParamSpec[] }> = {
  QUESTION: {
    params: [
      { name: 'schemaKey', source: 'questionSchemas' },
      { name: 'candidateGroups', source: 'userGroups', optional: true },
    ],
  },
  EXTERNAL: {
    params: [
      { name: 'schemaKey', source: 'questionSchemas' },
      { name: 'portalRecipient' },
      { name: 'portalLinkTtlDays', optional: true },
    ],
  },
  DOCUMENT: {
    params: [
      { name: 'documentType', source: 'documentTemplates' },
      { name: 'documentLocale', optional: true },
      { name: 'documentVariant', optional: true },
      { name: 'attach', optional: true },
    ],
  },
  NOTIFY: {
    params: [
      { name: 'notificationTo' },
      { name: 'notificationTemplate', optional: true },
      { name: 'notificationLocale', optional: true },
      { name: 'notificationVariant', optional: true },
      { name: 'notificationSubject', optional: true },
      { name: 'notificationBody', multiline: true, optional: true },
      { name: 'notificationChannels' },
    ],
  },
  CONNECTOR: { params: [{ name: 'connectorInstanceId', source: 'connectorInstances' }] },
  DMN: { params: [{ name: 'decisionTableReferenceKey', source: 'dmnTables' }] },
  EXPRESSION: {
    params: [
      { name: 'formula', multiline: true },
      { name: 'formulaResult' },
    ],
  },
  MAP_FIELDS: { params: [{ name: 'fieldMapping', multiline: true }] },
  SET_WORKFLOW_STATUS: { params: [{ name: 'targetWorkflowStatus' }] },
  SET_DOSSIER_STATUS: { params: [{ name: 'targetDossierStatus' }] },
  WAIT: { params: [{ name: 'duration' }] },
  DECISION: { params: [] },
}
const KIND_ORDER = Object.keys(KINDS) as StepKind[]
const OPERATORS: Record<Operator, string> = { EQ: '=', NE: '≠', GT: '>', GE: '≥', LT: '<', LE: '≤' }

const { t, te } = useI18n()
const options = ref<Record<string, ValueOption[] | null>>({})
const schemaFields = ref<Record<string, FieldDefinition[]>>({})
const templates = ref<DocumentTemplate[]>([])
const notificationTemplates = ref<NotificationTemplate[]>([])
const selectedType = computed(() => props.selectedType)

const stepIds = computed(() => definition.value.steps.map((s) => s.id).filter(Boolean))

/** Les champs du type alimentent les formules et les correspondances. */
const typeFields = computed(() => (selectedType.value?.fieldDefinitions ?? []).filter((f) => f.type !== 'REPEATABLE_GROUP'))
/** Un champ calculé est recalculé à chaque enregistrement : y écrire ne servirait à rien. */
const mappingTargets = computed(() => (selectedType.value ? typeFields.value.filter((f) => !f.formula) : null))

/** Sorties des tables DMN citées par les étapes, lues dans la table elle-même. */
const tableOutputs = ref<Record<string, string[]>>({})
const tableKeys = computed(() =>
  definition.value.steps.flatMap((s) => (s.kind === 'DMN' && s.params.decisionTableReferenceKey ? [s.params.decisionTableReferenceKey] : [])),
)
watch(
  () => tableKeys.value.join(' '),
  async () => {
    const missing = tableKeys.value.filter((k) => !tableOutputs.value[k])
    if (missing.length) {
      const found = await loadDecisionOutputs(missing)
      tableOutputs.value = { ...tableOutputs.value, ...found }
    }
  },
  { immediate: true },
)

/** Variables que le parcours produit : réponses des formulaires, résultats des calculs et sorties des tables DMN. */
const knownVariables = computed(() => {
  const names = new Set<string>()
  for (const s of definition.value.steps) {
    if ((s.kind === 'QUESTION' || s.kind === 'EXTERNAL') && s.params.schemaKey) {
      for (const f of schemaFields.value[s.params.schemaKey] ?? []) names.add(f.name)
    }
    if (s.kind === 'EXPRESSION' && s.params.formulaResult?.trim()) names.add(s.params.formulaResult.trim())
    if (s.kind === 'DMN') for (const name of tableOutputs.value[s.params.decisionTableReferenceKey ?? ''] ?? []) names.add(name)
  }
  return [...names].sort()
})

const suggestions = computed<SuggestionGroup[]>(() => [
  {
    label: selectedType.value ? t('admin.parcours.expr.typeFields', { type: selectedType.value.label }) : t('admin.parcours.expr.fields'),
    // Un champ sensible n'est pas exposé aux expressions : le proposer mènerait à une valeur toujours vide.
    items: typeFields.value.filter((f) => !f.sensitive).map((f) => ({ value: `dossier.fields.${f.name}`, label: `${f.label} (${f.name})` })),
  },
  {
    label: t('admin.parcours.expr.dossier'),
    items: [
      ...['reference', 'label', 'type', 'status'].map((k) => ({ value: `dossier.${k}`, label: t(`admin.parcours.expr.dossierKeys.${k}`) })),
      { value: 'now', label: t('admin.parcours.expr.now') },
    ],
  },
  { label: t('admin.parcours.expr.variables'), items: knownVariables.value.map((v) => ({ value: `variables.${v}`, label: v })) },
  {
    label: t('admin.parcours.expr.connector'),
    items: [
      { value: 'connectorResult.json.', label: t('admin.parcours.expr.connectorJson') },
      { value: 'connectorResult.status', label: t('admin.parcours.expr.connectorStatus') },
    ],
  },
  ...languageGroups(t),
])

/** Une adresse lue dans le dossier ou dans une variable : champs du type et variables du parcours. */
const recipientOptions = computed<ValueOption[]>(() => [
  ...typeFields.value.map((f) => ({ value: `dossierField:${f.name}`, label: `${f.label} (${f.name})` })),
  ...knownVariables.value.map((v) => ({ value: `variable:${v}`, label: `variable ${v}` })),
])

/**
 * Versions dont l'étape peut désigner la langue et la variante : les actives ; pour un modèle qui n'a encore que des
 * brouillons (créé dans l'assistant, activé à la mise en service), ces brouillons.
 */
function versionsOf(step: ParcoursStep): Array<DocumentTemplate | NotificationTemplate> {
  const all: Array<DocumentTemplate | NotificationTemplate> = step.kind === 'DOCUMENT'
    ? templates.value.filter((tpl) => tpl.templateKey === step.params.documentType)
    : notificationTemplates.value.filter((tpl) => tpl.templateKey === step.params.notificationTemplate)
  const active = all.filter((tpl) => tpl.status === 'ACTIVE')
  return active.length ? active : all.filter((tpl) => tpl.status === 'DRAFT')
}

/** Les modèles proposés : ceux en service, puis ceux qui n'ont encore qu'un brouillon. `null` : saisie libre. */
function templateOptions(active: ValueOption[] | null, all: Array<DocumentTemplate | NotificationTemplate>): ValueOption[] | null {
  const offered = [...(active ?? [])]
  for (const tpl of all.filter((x) => x.status === 'DRAFT')) {
    if (!offered.some((o) => o.value === tpl.templateKey)) {
      offered.push({ value: tpl.templateKey, label: `${tpl.label || tpl.templateKey} — ${t('admin.parcours.draftTemplate')}` })
    }
  }
  return offered.length ? offered : null
}

const documentOptions = computed(() => templateOptions(options.value.documentTemplates ?? null, templates.value))
const notificationOptions = computed(() =>
  templateOptions(
    notificationTemplates.value.filter((x) => x.status === 'ACTIVE').map((x) => ({ value: x.templateKey, label: x.label || x.templateKey }))
      .filter((o, i, list) => list.findIndex((x) => x.value === o.value) === i),
    notificationTemplates.value,
  ),
)

/** Paramètres qui désignent quelque chose d'existant, proposé d'après les choix déjà faits (modèle, type de dossier). */
function linkedOptions(step: ParcoursStep, name: string): ValueOption[] | null {
  if (name === 'portalRecipient' || name === 'notificationTo') return recipientOptions.value
  if (name === 'notificationTemplate') return notificationOptions.value
  if (!['documentLocale', 'documentVariant', 'notificationLocale', 'notificationVariant'].includes(name)) return null
  const values = versionsOf(step).map((tpl) => (name.endsWith('Locale') ? tpl.locale : tpl.variantKey))
  return [...new Set(values.filter((v): v is string => !!v))].sort().map((v) => ({ value: v, label: v }))
}

/** L'objet et le message n'ont de sens que sans gabarit ; langue et variante, qu'avec. */
function shown(step: ParcoursStep, name: string): boolean {
  if (step.kind !== 'NOTIFY') return true
  if (name === 'notificationSubject' || name === 'notificationBody') return !step.params.notificationTemplate
  if (name === 'notificationLocale' || name === 'notificationVariant') return !!step.params.notificationTemplate
  return true
}

/** Un gabarit exclut l'objet et le message, et ne part que par e-mail. */
function templateChosen(step: ParcoursStep, name: string) {
  if (name !== 'notificationTemplate') return
  if (step.params.notificationTemplate) {
    step.params.notificationChannels = 'EMAIL'
    delete step.params.notificationSubject
    delete step.params.notificationBody
  } else {
    delete step.params.notificationLocale
    delete step.params.notificationVariant
  }
}

const fromInput = (value: string | undefined) => /^(dossierField|variable):/.test(value ?? '')

function stepOption(id: string): string {
  const step = definition.value.steps.find((s) => s.id === id)
  return step?.label?.trim() ? `${id} — ${step.label.trim()}` : id
}

async function loadOptions() {
  for (const source of new Set(KIND_ORDER.flatMap((k) => KINDS[k].params.map((p) => p.source)).filter(Boolean) as string[])) {
    options.value[source] = await resolveValueSource(source)
  }
}

/** Une liste d'aide qui ne se charge pas (droit manquant, réseau) reste vide. */
async function optional<T>(load: () => Promise<T[]>): Promise<T[]> {
  try {
    return await load()
  } catch {
    return []
  }
}

/** De l'aide à la saisie : l'éditeur reste utilisable si elle ne se charge pas. Les listes se chargent en parallèle. */
async function loadDesignContext() {
  await Promise.all([
    loadDecisionOutputs(tableKeys.value).then((found) => (tableOutputs.value = found)),
    optional(() => listAllPages((page, size) => listDocumentTemplates(undefined, false, { page, size })))
      .then((found) => (templates.value = found)),
    // Réservé aux administrateurs : sans ce droit, la clé du gabarit se saisit.
    optional(() => listAllPages((page, size) => listNotificationTemplates({ page, size })))
      .then((found) => (notificationTemplates.value = found)),
    optional(() => listAllPages((page, size) => listTaskQuestionSchemas({ page, size })))
      .then((found) => (schemaFields.value = Object.fromEntries(found.map((s) => [s.schemaKey, s.fieldDefinitions])))),
  ])
}

/** Relit les listes, après la création sur place d'un formulaire par exemple. */
function reload() {
  void loadDesignContext()
  void loadOptions()
}

onMounted(reload)
defineExpose({ reload })

function addStep() {
  const base = 'etape'
  let n = definition.value.steps.length + 1
  while (stepIds.value.includes(`${base}${n}`)) n++
  definition.value.steps.push({ id: `${base}${n}`, label: '', kind: 'QUESTION', params: props.defaultGroup ? { candidateGroups: props.defaultGroup } : {}, next: null, branches: [], defaultNext: null })
}

function removeStep(i: number) {
  definition.value.steps.splice(i, 1)
}

function move(i: number, delta: number) {
  const steps = definition.value.steps
  const j = i + delta
  if (j < 0 || j >= steps.length) return
  ;[steps[i], steps[j]] = [steps[j], steps[i]]
}

function setKind(step: ParcoursStep, kind: StepKind) {
  step.kind = kind
  step.params = kind === 'NOTIFY' ? { notificationChannels: 'EMAIL' } : {}
  step.branches = []
  step.next = null
  step.defaultNext = null
  if (kind === 'DECISION') step.branches = [{ variable: '', operator: 'EQ', value: '', next: '' }]
}

function addBranch(step: ParcoursStep) {
  step.branches = [...(step.branches ?? []), { variable: '', operator: 'EQ', value: '', next: '' }]
}

function optionsFor(spec: ParamSpec): ValueOption[] | null {
  return spec.source ? (options.value[spec.source] ?? null) : null
}

</script>

<template>
  <div class="parcours-steps">
      <h2>{{ t('admin.parcours.steps') }}</h2>
      <p class="parcours__hint">{{ t('admin.parcours.stepsHint') }}</p>
      <article v-for="(s, i) in definition.steps" :key="i" class="parcours__step" data-testid="parcours-step">
        <header class="parcours__row">
          <strong>{{ i + 1 }}.</strong>
          <input v-model="s.id" :aria-label="t('admin.parcours.stepId')" required pattern="[a-z][A-Za-z0-9]{0,39}" data-testid="step-id" />
          <input v-model="s.label" :aria-label="t('admin.parcours.stepLabel')" :placeholder="t('admin.parcours.stepLabelPlaceholder')" />
          <select :value="s.kind" :aria-label="t('admin.parcours.stepKind')" data-testid="step-kind" @change="setKind(s, ($event.target as HTMLSelectElement).value as StepKind)">
            <option v-for="k in KIND_ORDER" :key="k" :value="k">{{ labelOr(`admin.parcours.kinds.${k}`, k) }}</option>
          </select>
          <button type="button" :aria-label="t('admin.parcours.up')" @click="move(i, -1)">↑</button>
          <button type="button" :aria-label="t('admin.parcours.down')" @click="move(i, 1)">↓</button>
          <button type="button" :aria-label="t('admin.parcours.removeStep')" data-testid="step-remove" @click="removeStep(i)">✕</button>
        </header>

        <template v-if="s.kind !== 'DECISION'">
          <template v-for="spec in KINDS[s.kind].params" :key="spec.name">
          <label v-if="shown(s, spec.name)" class="parcours__param">{{ labelOr(`admin.parcours.params.${spec.name}`, spec.name) }}
            <select v-if="spec.name === 'targetWorkflowStatus'" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`">
              <option value="" />
              <option v-for="st in definition.statuses.filter((x) => x.code)" :key="st.code" :value="st.code">{{ st.label || st.code }}</option>
            </select>
            <select v-else-if="spec.name === 'targetDossierStatus'" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`">
              <option value="" /><option v-for="d in DOSSIER_STATUSES" :key="d" :value="d">{{ d }}</option>
            </select>
            <select v-else-if="spec.name === 'documentType' && documentOptions" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`">
              <option value="" /><option v-for="o in documentOptions" :key="o.value" :value="o.value">{{ o.label }}</option>
            </select>
            <select v-else-if="optionsFor(spec)" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`">
              <option value="" /><option v-for="o in optionsFor(spec)!" :key="o.value" :value="o.value">{{ o.label }}</option>
            </select>
            <ReferenceSelect v-else-if="linkedOptions(s, spec.name)" v-model="s.params[spec.name]" :options="linkedOptions(s, spec.name)"
              :testid="`param-${spec.name}`" allow-custom @update:model-value="templateChosen(s, spec.name)" />
            <FieldMappingEditor v-else-if="spec.name === 'fieldMapping'" v-model="s.params[spec.name]" :targets="mappingTargets" :suggestions="suggestions" />
            <ExpressionInput v-else-if="spec.name === 'formula'" v-model="s.params[spec.name]" multiline :suggestions="suggestions"
              :placeholder="t('admin.parcours.expr.formulaPlaceholder')" :testid="`param-${spec.name}`" />
            <textarea v-else-if="spec.multiline" v-model="s.params[spec.name]" rows="2" :data-testid="`param-${spec.name}`" />
            <input v-else-if="spec.name === 'notificationTemplate'" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`"
              @change="templateChosen(s, spec.name)" />
            <input v-else v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`" />
            <small v-if="te(`admin.parcours.paramHints.${spec.name}`)" class="parcours__hint">{{ t(`admin.parcours.paramHints.${spec.name}`) }}</small>
            <small v-if="spec.name === 'notificationTo' && fromInput(s.params.notificationTo)" class="parcours__warn" data-testid="recipient-warning">
              {{ t('admin.parcours.recipientFromInput') }}
            </small>
          </label>
          </template>
          <label class="parcours__param">{{ t('admin.parcours.next') }}
            <select v-model="s.next"><option :value="null">{{ t('admin.parcours.nextStep') }}</option><option v-for="id in stepIds.filter((x) => x !== s.id)" :key="id" :value="id">{{ stepOption(id) }}</option><option value="end">{{ t('admin.parcours.end') }}</option></select>
          </label>
        </template>

        <template v-else>
          <div v-for="(b, j) in s.branches" :key="j" class="parcours__row" data-testid="branch">
            {{ t('admin.parcours.if') }} <input v-model="b.variable" list="parcours-variables" :aria-label="t('admin.parcours.variableAria')" :placeholder="t('admin.parcours.variable')" data-testid="branch-variable" />
            <select v-model="b.operator" :aria-label="t('admin.parcours.operator')"><option v-for="(sym, op) in OPERATORS" :key="op" :value="op">{{ sym }}</option></select>
            <input v-model="b.value" :aria-label="t('admin.parcours.valueAria')" :placeholder="t('admin.parcours.value')" />
            {{ t('admin.parcours.then') }}
            <select v-model="b.next" :aria-label="t('admin.parcours.target')" data-testid="branch-next"><option value="" /><option v-for="id in stepIds" :key="id" :value="id">{{ stepOption(id) }}</option><option value="end">{{ t('admin.parcours.end') }}</option></select>
            <button type="button" :aria-label="t('admin.parcours.removeCondition')" @click="s.branches!.splice(j, 1)">✕</button>
          </div>
          <button type="button" @click="addBranch(s)">{{ t('admin.parcours.addCondition') }}</button>
          <label class="parcours__param">{{ t('admin.parcours.otherwise') }}
            <select v-model="s.defaultNext" data-testid="step-default"><option :value="null" /><option v-for="id in stepIds" :key="id" :value="id">{{ stepOption(id) }}</option><option value="end">{{ t('admin.parcours.end') }}</option></select>
          </label>
        </template>
      </article>
      <button type="button" data-testid="step-add" @click="addStep">{{ t('admin.parcours.addStep') }}</button>
      <label class="parcours__close">
        <input v-model="definition.closeDossierOnEnd" type="checkbox" data-testid="close-dossier-on-end" />
        {{ t('admin.parcours.closeDossierOnEnd') }}
      </label>
      <p class="parcours__hint">{{ t('admin.parcours.closeDossierOnEndHint') }}</p>
      <datalist id="parcours-variables"><option v-for="v in knownVariables" :key="v" :value="v" /></datalist>

  </div>
</template>

<style scoped>
.parcours__row { display: flex; gap: 0.5rem; align-items: center; flex-wrap: wrap; margin-bottom: 0.4rem; }
.parcours__step { border: 1px solid var(--color-border, #ccc); border-radius: 6px; padding: 0.6rem; margin-bottom: 0.6rem; }
.parcours__param { display: flex; flex-direction: column; gap: 0.2rem; margin: 0.3rem 0; }
.parcours__hint { color: var(--color-text-muted, #555); }
.parcours__warn { color: #8a4b08; }
.parcours__close { display: flex; gap: 0.4rem; align-items: center; margin-top: 0.8rem; }
</style>

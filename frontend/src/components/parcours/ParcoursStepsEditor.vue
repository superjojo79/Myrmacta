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
import type { DocumentTemplate, DossierType, FieldDefinition } from '@/api/types'
import ReferenceSelect from '@/components/common/ReferenceSelect.vue'
import ExpressionInput from '@/components/parcours/ExpressionInput.vue'
import FieldMappingEditor from '@/components/parcours/FieldMappingEditor.vue'
import { languageGroups, type SuggestionGroup } from '@/components/expression/suggestions'
import { loadDecisionOutputs } from '@/components/expression/variables'
import { DOSSIER_STATUSES } from './definition'

/**
 * Étapes d'un parcours : partagées entre le concepteur de parcours (§88) et l'assistant de mise en service (§186).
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
  NOTIFY: { params: [{ name: 'notificationChannels' }] },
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

/** Paramètres qui désignent quelque chose d'existant, proposé d'après les choix déjà faits (modèle, type de dossier). */
function linkedOptions(step: ParcoursStep, name: string): ValueOption[] | null {
  if (name === 'portalRecipient') {
    return [
      ...typeFields.value.map((f) => ({ value: `dossierField:${f.name}`, label: `${f.label} (${f.name})` })),
      ...knownVariables.value.map((v) => ({ value: `variable:${v}`, label: `variable ${v}` })),
    ]
  }
  if (name !== 'documentLocale' && name !== 'documentVariant') return null
  const values = templates.value
    .filter((tpl) => tpl.status === 'ACTIVE' && tpl.templateKey === step.params.documentType)
    .map((tpl) => (name === 'documentLocale' ? tpl.locale : tpl.variantKey))
  return [...new Set(values.filter((v): v is string => !!v))].sort().map((v) => ({ value: v, label: v }))
}

function stepOption(id: string): string {
  const step = definition.value.steps.find((s) => s.id === id)
  return step?.label?.trim() ? `${id} — ${step.label.trim()}` : id
}

async function loadOptions() {
  for (const source of new Set(KIND_ORDER.flatMap((k) => KINDS[k].params.map((p) => p.source)).filter(Boolean) as string[])) {
    options.value[source] = await resolveValueSource(source)
  }
}

/** De l'aide à la saisie : l'éditeur reste utilisable si elle ne se charge pas. */
async function loadDesignContext() {
  tableOutputs.value = await loadDecisionOutputs(tableKeys.value)
  try {
    templates.value = await listAllPages((page, size) => listDocumentTemplates(undefined, false, { page, size }))
  } catch {
    templates.value = []
  }
  try {
    const schemas = await listAllPages((page, size) => listTaskQuestionSchemas({ page, size }))
    schemaFields.value = Object.fromEntries(schemas.map((s) => [s.schemaKey, s.fieldDefinitions]))
  } catch {
    schemaFields.value = {}
  }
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
  step.params = {}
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
          <label v-for="spec in KINDS[s.kind].params" :key="spec.name" class="parcours__param">{{ labelOr(`admin.parcours.params.${spec.name}`, spec.name) }}
            <select v-if="spec.name === 'targetWorkflowStatus'" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`">
              <option value="" />
              <option v-for="st in definition.statuses.filter((x) => x.code)" :key="st.code" :value="st.code">{{ st.label || st.code }}</option>
            </select>
            <select v-else-if="spec.name === 'targetDossierStatus'" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`">
              <option value="" /><option v-for="d in DOSSIER_STATUSES" :key="d" :value="d">{{ d }}</option>
            </select>
            <select v-else-if="optionsFor(spec)" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`">
              <option value="" /><option v-for="o in optionsFor(spec)!" :key="o.value" :value="o.value">{{ o.label }}</option>
            </select>
            <ReferenceSelect v-else-if="linkedOptions(s, spec.name)" v-model="s.params[spec.name]" :options="linkedOptions(s, spec.name)"
              :testid="`param-${spec.name}`" allow-custom />
            <FieldMappingEditor v-else-if="spec.name === 'fieldMapping'" v-model="s.params[spec.name]" :targets="mappingTargets" :suggestions="suggestions" />
            <ExpressionInput v-else-if="spec.name === 'formula'" v-model="s.params[spec.name]" multiline :suggestions="suggestions"
              :placeholder="t('admin.parcours.expr.formulaPlaceholder')" :testid="`param-${spec.name}`" />
            <textarea v-else-if="spec.multiline" v-model="s.params[spec.name]" rows="2" :data-testid="`param-${spec.name}`" />
            <input v-else v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`" />
            <small v-if="te(`admin.parcours.paramHints.${spec.name}`)" class="parcours__hint">{{ t(`admin.parcours.paramHints.${spec.name}`) }}</small>
          </label>
          <label class="parcours__param">{{ t('admin.parcours.next') }}
            <select v-model="s.next"><option :value="null">{{ t('admin.parcours.nextStep') }}</option><option v-for="id in stepIds.filter((x) => x !== s.id)" :key="id" :value="id">{{ stepOption(id) }}</option></select>
          </label>
        </template>

        <template v-else>
          <div v-for="(b, j) in s.branches" :key="j" class="parcours__row" data-testid="branch">
            {{ t('admin.parcours.if') }} <input v-model="b.variable" list="parcours-variables" :aria-label="t('admin.parcours.variableAria')" :placeholder="t('admin.parcours.variable')" data-testid="branch-variable" />
            <select v-model="b.operator" :aria-label="t('admin.parcours.operator')"><option v-for="(sym, op) in OPERATORS" :key="op" :value="op">{{ sym }}</option></select>
            <input v-model="b.value" :aria-label="t('admin.parcours.valueAria')" :placeholder="t('admin.parcours.value')" />
            {{ t('admin.parcours.then') }}
            <select v-model="b.next" :aria-label="t('admin.parcours.target')"><option value="" /><option v-for="id in stepIds" :key="id" :value="id">{{ stepOption(id) }}</option></select>
            <button type="button" :aria-label="t('admin.parcours.removeCondition')" @click="s.branches!.splice(j, 1)">✕</button>
          </div>
          <button type="button" @click="addBranch(s)">{{ t('admin.parcours.addCondition') }}</button>
          <label class="parcours__param">{{ t('admin.parcours.otherwise') }}
            <select v-model="s.defaultNext" data-testid="step-default"><option :value="null" /><option v-for="id in stepIds" :key="id" :value="id">{{ stepOption(id) }}</option></select>
          </label>
        </template>
      </article>
      <button type="button" data-testid="step-add" @click="addStep">{{ t('admin.parcours.addStep') }}</button>
      <datalist id="parcours-variables"><option v-for="v in knownVariables" :key="v" :value="v" /></datalist>

  </div>
</template>

<style scoped>
.parcours__row { display: flex; gap: 0.5rem; align-items: center; flex-wrap: wrap; margin-bottom: 0.4rem; }
.parcours__step { border: 1px solid var(--color-border, #ccc); border-radius: 6px; padding: 0.6rem; margin-bottom: 0.6rem; }
.parcours__param { display: flex; flex-direction: column; gap: 0.2rem; margin: 0.3rem 0; }
.parcours__hint { color: var(--color-text-muted, #555); }
</style>

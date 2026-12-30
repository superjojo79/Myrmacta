<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { labelOr } from '@/i18n'
import type { Operator, ParcoursDefinition, ParcoursStep, StepKind } from '@/api/parcours'
import { resolveValueSource } from '@/components/workflow/bpmn-blocks/valueSourceResolver'
import type { ValueOption } from '@/components/workflow/bpmn-blocks/types'
import { listTaskQuestionSchemas } from '@/api/taskQuestionSchemas'
import { listDocumentTemplates } from '@/api/admin'
import { listAllPages } from '@/api/page'
import { listNotificationTemplates, type NotificationTemplate } from '@/api/notificationTemplates'
import { getConnector } from '@/api/admin'
import type { DocumentTemplate, DossierType, FieldDefinition } from '@/api/types'
import ReferenceSelect from '@/components/common/ReferenceSelect.vue'
import DurationInput from '@/components/parcours/DurationInput.vue'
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
  CONNECTOR: {
    params: [
      { name: 'connectorInstanceId', source: 'connectorInstances' },
      { name: 'connectorOperation', source: 'connectorOperations', optional: true },
      { name: 'connectorRequest', multiline: true, optional: true },
    ],
  },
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

/**
 * TODO §88/#315 (D-PARCOURS-HTTP) — opération du contrat et requête d'une étape CONNECTOR : elles ne s'affichent que si
 * elles ont un sens pour l'instance choisie. Les opérations viennent du contrat actif (TODO §158) ; le type de
 * l'instance (`http-rest`) se lit par l'API d'administration — sans ce droit, un contrat présent suffit.
 */
const contractOptions = ref<Record<string, ValueOption[] | null>>({})
/** Type `http-rest` par instance : `true`/`false` connu, `undefined` inconnu (accès refusé — revue M4). */
const httpRestInstances = ref<Record<string, boolean | undefined>>({})
/** Génération des lectures : une réponse périmée (rechargement, changement d'instance) n'écrase plus rien (B3). */
let connectorGeneration = 0

/** Opérations du contrat et type de chaque instance citée par une étape CONNECTOR ; les réponses périmées sont ignorées. */
async function loadConnectorContext() {
  const generation = ++connectorGeneration
  const instances = [
    ...new Set(
      definition.value.steps
        .filter((s) => s.kind === 'CONNECTOR' && s.params.connectorInstanceId)
        .map((s) => s.params.connectorInstanceId as string),
    ),
  ]
  const missing = instances.filter((id) => !(id in contractOptions.value))
  await Promise.all(
    missing.map(async (id) => {
      const operations = await resolveValueSource('connectorOperations', { instanceId: id })
      let httpRest: boolean | undefined
      try {
        const connector = await getConnector(id)
        httpRest = connector.connectorType === 'http-rest'
      } catch {
        // Sans le droit de lire l'instance, son type est inconnu : la requête s'affiche (revue M4), on ne la masque pas.
        httpRest = undefined
      }
      if (generation !== connectorGeneration) return
      contractOptions.value = { ...contractOptions.value, [id]: operations }
      httpRestInstances.value = { ...httpRestInstances.value, [id]: httpRest }
    }),
  )
}

// Pas d'exécution immédiate : le montage appelle déjà `reload`, qui lit ce contexte une seule fois.
watch(
  () => definition.value.steps.map((s) => (s.kind === 'CONNECTOR' ? s.params.connectorInstanceId ?? '' : '')),
  () => {
    void loadConnectorContext()
  },
)

/**
 * Revue M1 (#315) : l'opération s'efface sur l'événement de changement du sélecteur d'instance — pas en comparant des
 * états mémorisés, qui effaçaient aussi l'opération d'une étape renommée ou recréée avec le même identifiant.
 * La requête écrite reste (B3) : un indice signale qu'elle visait l'instance précédente, jusqu'à ce qu'elle soit corrigée.
 */
/** Requête visant l'instance précédente (B3) : l'indice disparaît dès que la requête est retouchée. */
const staleRequestByStep = ref<Record<string, boolean>>({})

function instanceChanged(step: ParcoursStep) {
  delete step.params.connectorOperation
  if (step.params.connectorRequest) {
    staleRequestByStep.value = { ...staleRequestByStep.value, [step.id]: true }
  }
}

function requestEdited(step: ParcoursStep) {
  if (staleRequestByStep.value[step.id]) {
    const next = { ...staleRequestByStep.value }
    delete next[step.id]
    staleRequestByStep.value = next
  }
}

/** Opérations du contrat actif de l'instance choisie dans l'étape ; `null` : pas de contrat (ou illisible). */
function operationsOf(step: ParcoursStep): ValueOption[] | null {
  const instance = step.params.connectorInstanceId
  return instance ? (contractOptions.value[instance] ?? null) : null
}

/** L'opération ne s'affiche que si l'instance a un contrat — ou si une valeur existe déjà (relisible, corrigible). */
function showsOperation(step: ParcoursStep): boolean {
  return operationsOf(step) != null || !!step.params.connectorOperation
}

/** La requête s'affiche pour une instance `http-rest`, ou de type inconnu (accès refusé) — ou si une valeur existe. */
function showsRequest(step: ParcoursStep): boolean {
  const instance = step.params.connectorInstanceId
  if (!instance) return !!step.params.connectorRequest
  return httpRestInstances.value[instance] !== false || !!step.params.connectorRequest
}

/** Sorties de l'étape HTTP : une étape « Renseigner des champs » insérée juste après, lisant connectorResult.json. */
function addOutputMapping(i: number) {
  const steps = definition.value.steps
  const after = steps[i]
  let n = steps.length + 1
  while (stepIds.value.includes(`etape${n}`)) n++
  const inserted: ParcoursStep = {
    id: `etape${n}`,
    label: '',
    kind: 'MAP_FIELDS',
    params: { fieldMapping: '' },
    next: after.next,
    branches: [],
    defaultNext: null,
  }
  steps.splice(i + 1, 0, inserted)
  // Relecture #315 (point 1) : seul un `next` explicite vise l'étape insérée ; un `next` null reste null —
  // l'étape insérée suit déjà dans l'ordre, l'expliciter serait un changement de sens.
  if (after.next != null) after.next = inserted.id
}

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
  if (step.kind === 'CONNECTOR') {
    if (name === 'connectorOperation') return showsOperation(step)
    if (name === 'connectorRequest') return showsRequest(step)
  }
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

/**
 * #315 (lot 2) — écrit un paramètre du bloc « Rappel et expiration » : une valeur vidée disparaît du paramètre au lieu
 * de rester une chaîne vide que le compilateur refuserait comme durée ou destinataire.
 */
function setTimerParam(step: ParcoursStep, name: string, value: string | null | undefined) {
  if (value == null || value === '') delete step.params[name]
  else step.params[name] = value
}

/** Le bloc « Rappel et expiration » n’existe que sur les étapes QUESTION et EXTERNAL, et s’ouvre si l’un est réglé. */
const TIMED_KINDS: StepKind[] = ['QUESTION', 'EXTERNAL']
const TIMER_KEYS = ['reminderAfter', 'reminderTo', 'reminderSubject', 'reminderBody', 'timeoutAfter', 'timeoutNext']
function hasTimers(step: ParcoursStep): boolean {
  return TIMER_KEYS.some((k) => !!step.params[k])
}

function stepOption(id: string): string {
  const step = definition.value.steps.find((s) => s.id === id)
  return step?.label?.trim() ? `${id} — ${step.label.trim()}` : id
}

async function loadOptions() {
  // `connectorOperations` dépend de l'instance choisie dans chaque étape : chargée par le guetteur dédié.
  const sources = new Set(KIND_ORDER.flatMap((k) => KINDS[k].params.map((p) => p.source)).filter(Boolean) as string[])
  sources.delete('connectorOperations')
  for (const source of sources) {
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

/** Relit les listes, après la création sur place d'un formulaire par exemple ; les caches d'instances sont vidés (B3). */
function reload() {
  connectorGeneration++
  contractOptions.value = {}
  httpRestInstances.value = {}
  void loadDesignContext()
  void loadOptions()
  void loadConnectorContext()
}

onMounted(reload)
defineExpose({ reload })

function addStep() {
  const base = 'etape'
  let n = definition.value.steps.length + 1
  while (stepIds.value.includes(`${base}${n}`)) n++
  definition.value.steps.push({ id: `${base}${n}`, label: '', kind: 'QUESTION', params: props.defaultGroup ? { candidateGroups: props.defaultGroup } : {}, next: null, branches: [], defaultNext: null })
}

/**
 * Revue M2 / relecture #315 (point 2, N4, N5) : supprimer une étape ne laisse aucune référence morte, sans
 * changer le sens métier en silence. Un `next` explicite vise le successeur de l'étape supprimée (son `next`
 * explicite, sinon l'étape qui la suit dans l'ordre), jamais une étape vers elle-même ; les branches et le
 * `defaultNext` sont vidés — l'utilisateur choisit, le serveur refuse une valeur restée vide ; supprimer une
 * DECISION vide aussi les `next` (pas de successeur évident) ; le prédécesseur implicite (`next` null) qui
 * suivait l'étape supprimée reprend son `next` explicite s'il y en avait un.
 */
function removeStep(i: number) {
  const steps = definition.value.steps
  const removed = steps[i]
  const isDecision = removed.kind === 'DECISION'
  const successor = removed.next ?? steps[i + 1]?.id ?? 'end'
  // une DECISION n'a jamais de next (le serveur le refuse) : ce n'est pas un prédécesseur implicite
  const implicitPredecessor = i > 0 && steps[i - 1].next == null && steps[i - 1].kind !== 'DECISION' ? steps[i - 1] : null
  steps.splice(i, 1)
  let clearedNext = false
  for (const s of steps) {
    if (s.next === removed.id) {
      if (isDecision || successor === s.id) {
        s.next = null
        clearedNext = true
      } else {
        s.next = successor
      }
    }
    if (s.defaultNext === removed.id) s.defaultNext = null
    // #315 (lot 2) : la cible d’expiration suit le sort du `defaultNext` — vidée, l’utilisateur choisit.
    if (s.params.timeoutNext === removed.id) delete s.params.timeoutNext
    for (const b of s.branches ?? []) {
      if (b.next === removed.id) b.next = ''
    }
  }
  if (!isDecision && implicitPredecessor) {
    if (removed.next === implicitPredecessor.id) {
      // le next explicite de l'étape supprimée bouclait sur son prédécesseur : rester en « étape suivante »
      clearedNext = true
    } else if (removed.next != null) {
      implicitPredecessor.next = removed.next
    }
  }
  if (clearedNext) showClearedNextHint()
}

/** Un `next` vidée vaut null : « l'étape suivante dans l'ordre » — bref message à l'écran. */
const clearedNextHint = ref(false)
let clearedNextTimer: ReturnType<typeof setTimeout> | undefined

function showClearedNextHint() {
  clearedNextHint.value = true
  clearTimeout(clearedNextTimer)
  clearedNextTimer = setTimeout(() => {
    clearedNextHint.value = false
  }, 8000)
}

onBeforeUnmount(() => clearTimeout(clearedNextTimer))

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
      <p v-if="clearedNextHint" class="parcours__hint" data-testid="remove-next-hint">{{ t('admin.parcours.removedNextCleared') }}</p>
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
            <select v-else-if="spec.name === 'connectorInstanceId'" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`" @change="instanceChanged(s)">
              <option value="" /><option v-for="o in optionsFor(spec) ?? []" :key="o.value" :value="o.value">{{ o.label }}</option>
            </select>
            <select v-else-if="optionsFor(spec)" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`">
              <option value="" /><option v-for="o in optionsFor(spec)!" :key="o.value" :value="o.value">{{ o.label }}</option>
            </select>
            <ReferenceSelect v-else-if="linkedOptions(s, spec.name)" v-model="s.params[spec.name]" :options="linkedOptions(s, spec.name)"
              :testid="`param-${spec.name}`" allow-custom @update:model-value="templateChosen(s, spec.name)" />
            <FieldMappingEditor v-else-if="spec.name === 'fieldMapping'" v-model="s.params[spec.name]" :targets="mappingTargets" :suggestions="suggestions" />
            <template v-else-if="spec.name === 'connectorOperation'">
              <select v-if="operationsOf(s)" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`">
                <option value="" />
                <option v-if="s.params[spec.name] && !operationsOf(s)!.some((o) => o.value === s.params[spec.name])"
                  :value="s.params[spec.name]">{{ s.params[spec.name] }} — {{ t('admin.parcours.operationMissing') }}</option>
                <option v-for="o in operationsOf(s)!" :key="o.value" :value="o.value">{{ o.label }}</option>
              </select>
              <input v-else v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`" />
            </template>
            <ExpressionInput v-else-if="spec.name === 'connectorRequest'" v-model="s.params[spec.name]" multiline :suggestions="suggestions"
              :placeholder="t('admin.parcours.requestPlaceholder')" :testid="`param-${spec.name}`" @update:model-value="requestEdited(s)" />
            <ExpressionInput v-else-if="spec.name === 'formula'" v-model="s.params[spec.name]" multiline :suggestions="suggestions"
              :placeholder="t('admin.parcours.expr.formulaPlaceholder')" :testid="`param-${spec.name}`" />
            <textarea v-else-if="spec.multiline" v-model="s.params[spec.name]" rows="2" :data-testid="`param-${spec.name}`" />
            <input v-else-if="spec.name === 'notificationTemplate'" v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`"
              @change="templateChosen(s, spec.name)" />
            <input v-else v-model="s.params[spec.name]" :data-testid="`param-${spec.name}`" />
            <small v-if="te(`admin.parcours.paramHints.${spec.name}`)" class="parcours__hint">{{ t(`admin.parcours.paramHints.${spec.name}`) }}</small>
            <small v-if="spec.name === 'connectorRequest' && staleRequestByStep[s.id]" class="parcours__warn" data-testid="stale-request-hint">
              {{ t('admin.parcours.requestStaleInstance') }}
            </small>
            <small v-if="spec.name === 'notificationTo' && fromInput(s.params.notificationTo)" class="parcours__warn" data-testid="recipient-warning">
              {{ t('admin.parcours.recipientFromInput') }}
            </small>
          </label>
          </template>
          <div v-if="s.kind === 'CONNECTOR' && (showsOperation(s) || showsRequest(s))" class="parcours__hint" data-testid="connector-secrets-hint">
            {{ t('admin.parcours.secretsHint') }}
          </div>
          <button v-if="s.kind === 'CONNECTOR' && (s.params.connectorOperation || s.params.connectorRequest)" type="button" class="parcours__map" data-testid="add-output-mapping" @click="addOutputMapping(i)">
            {{ t('admin.parcours.mapOutputs') }}
          </button>
          <details v-if="TIMED_KINDS.includes(s.kind)" class="parcours__timers" data-testid="step-timers" :open="hasTimers(s)">
            <summary>{{ t('admin.parcours.timers.title') }}</summary>
            <p class="parcours__hint">{{ t('admin.parcours.timers.hint') }}</p>
            <fieldset class="parcours__timer">
              <legend>{{ t('admin.parcours.timers.reminder') }}</legend>
              <label class="parcours__param">{{ t('admin.parcours.params.reminderAfter') }}
                <DurationInput :model-value="s.params.reminderAfter" testid="param-reminderAfter"
                  @update:model-value="setTimerParam(s, 'reminderAfter', $event)" />
              </label>
              <label class="parcours__param">{{ t('admin.parcours.params.reminderTo') }}
                <ReferenceSelect :model-value="s.params.reminderTo" :options="recipientOptions" allow-custom
                  testid="param-reminderTo" @update:model-value="setTimerParam(s, 'reminderTo', $event)" />
                <small v-if="fromInput(s.params.reminderTo)" class="parcours__warn" data-testid="recipient-warning">
                  {{ t('admin.parcours.recipientFromInput') }}
                </small>
              </label>
              <label class="parcours__param">{{ t('admin.parcours.params.reminderSubject') }}
                <input :value="s.params.reminderSubject" :data-testid="'param-reminderSubject'"
                  @input="setTimerParam(s, 'reminderSubject', ($event.target as HTMLInputElement).value)" />
              </label>
              <label class="parcours__param">{{ t('admin.parcours.params.reminderBody') }}
                <textarea :value="s.params.reminderBody" rows="2" :data-testid="'param-reminderBody'"
                  @input="setTimerParam(s, 'reminderBody', ($event.target as HTMLTextAreaElement).value)" />
              </label>
              <p v-if="!s.params.reminderSubject || !s.params.reminderBody" class="parcours__hint" data-testid="reminder-defaults">
                {{ t('admin.parcours.timers.reminderDefaults') }}
              </p>
            </fieldset>
            <fieldset class="parcours__timer">
              <legend>{{ t('admin.parcours.timers.expiration') }}</legend>
              <label class="parcours__param">{{ t('admin.parcours.params.timeoutAfter') }}
                <DurationInput :model-value="s.params.timeoutAfter" testid="param-timeoutAfter"
                  @update:model-value="setTimerParam(s, 'timeoutAfter', $event)" />
              </label>
              <label class="parcours__param">{{ t('admin.parcours.params.timeoutNext') }}
                <select :value="s.params.timeoutNext" data-testid="param-timeoutNext"
                  @change="setTimerParam(s, 'timeoutNext', ($event.target as HTMLSelectElement).value)">
                  <option value="">{{ t('admin.parcours.timers.noTimeout') }}</option>
                  <option v-for="id in stepIds.filter((x) => x !== s.id)" :key="id" :value="id">{{ stepOption(id) }}</option>
                  <option value="end">{{ t('admin.parcours.end') }}</option>
                </select>
              </label>
              <small v-if="s.params.timeoutAfter && !s.params.timeoutNext" class="parcours__warn" data-testid="timeout-missing-target">
                {{ t('admin.parcours.timers.timeoutMissingTarget') }}
              </small>
            </fieldset>
          </details>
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
.parcours__map { align-self: flex-start; margin: 0.3rem 0; }
.parcours__warn { color: #8a4b08; }
.parcours__close { display: flex; gap: 0.4rem; align-items: center; margin-top: 0.8rem; }
.parcours__timers { border: 1px dashed var(--color-border, #ccc); border-radius: 6px; padding: 0.4rem 0.6rem; margin: 0.3rem 0; }
.parcours__timers summary { cursor: pointer; font-weight: 500; }
.parcours__timer { border: none; padding: 0; margin: 0.3rem 0; }
</style>

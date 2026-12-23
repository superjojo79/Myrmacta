<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, onMounted, ref, watch } from 'vue'
import { RouterLink } from 'vue-router'
import { toProblemDetail } from '@/api/http'
import { blankDefinition as blank, cleanedDefinition as cleaned, DOSSIER_STATUSES } from '@/components/parcours/definition'
import ParcoursStepsEditor from '@/components/parcours/ParcoursStepsEditor.vue'
import {
  compileParcours,
  deleteParcours,
  getParcours,
  listParcours,
  previewParcours,
  saveParcours,
  type CompileResult,
  type ParcoursDefinition,
  type ParcoursSummary,
} from '@/api/parcours'
import { listAllDossierTypes } from '@/api/dossierTypes'
import type { DossierType } from '@/api/types'
import BpmnCanvas from '@/components/workflow/BpmnCanvas.vue'

/**
 * TODO §88 (LC5) — concepteur de parcours : on enchaîne des étapes lisibles (question, document, notification, décision…) ;
 * le serveur les compile en BPMN (sens unique, liste blanche inchangée) et dépose un BROUILLON à relire dans Admin → Brouillons.
 * Un parcours se modifie ici, pas dans le BPMN généré.
 */
const { t } = useI18n()
const items = ref<ParcoursSummary[]>([])
const editing = ref<boolean>(false)
const isNew = ref(true)
const key = ref('')
const label = ref('')
const version = ref<number | null>(null)
const definition = ref<ParcoursDefinition>(blank())
const result = ref<CompileResult | null>(null)
const replaceDraft = ref(false)
const savedSnapshot = ref('')
const dossierTypes = ref<DossierType[]>([])
const busy = ref(false)
const error = ref<string | null>(null)
const notice = ref<string | null>(null)

/** Les boutons de compilation travaillent sur la version enregistrée : on les bloque tant que le formulaire a des modifications. */
const dirty = computed(() => JSON.stringify([label.value, definition.value]) !== savedSnapshot.value)
/** Type de dossier sur lequel on travaille. */
const selectedType = computed(() => dossierTypes.value.find((d) => d.code === definition.value.dossierTypeCode) ?? null)

/** Le type de dossier démarre un workflow par sa clé : on signale quand ce n'est pas ce parcours. */
const typeWorkflowMismatch = computed(() =>
  selectedType.value && key.value.trim() && selectedType.value.workflowKey !== key.value.trim() ? selectedType.value.workflowKey : null,
)

function onTypeChange() {
  if (isNew.value && !key.value.trim() && selectedType.value?.workflowKey) key.value = selectedType.value.workflowKey
}

async function refresh() {
  try {
    items.value = await listParcours()
  } catch (e) {
    error.value = toProblemDetail(e).detail ?? t('admin.parcours.errors.load')
  }
}

/** Types de dossier : de l'aide à la saisie, l'écran reste utilisable s'ils ne se chargent pas. */
async function loadTypes() {
  try {
    dossierTypes.value = await listAllDossierTypes()
  } catch {
    dossierTypes.value = []
  }
}

// Un aperçu ou un résultat de compilation décrit la version qui a été compilée : il n'est plus d'actualité dès que l'on modifie.
watch(dirty, (isDirty) => {
  if (isDirty) result.value = null
})

function snapshot() {
  savedSnapshot.value = JSON.stringify([label.value, definition.value])
}

function fresh() {
  isNew.value = true
  key.value = ''
  label.value = ''
  version.value = null
  definition.value = blank()
  result.value = null
  replaceDraft.value = false
  error.value = null
  notice.value = null
  editing.value = true
  snapshot()
  void loadTypes()
}

async function open(k: string) {
  error.value = null
  notice.value = null
  result.value = null
  replaceDraft.value = false
  try {
    const p = await getParcours(k)
    isNew.value = false
    key.value = p.key
    label.value = p.label
    version.value = p.version
    definition.value = p.definition
    editing.value = true
    snapshot()
    void loadTypes()
  } catch (e) {
    error.value = toProblemDetail(e).detail ?? t('admin.parcours.errors.load')
  }
}

async function run<T>(action: () => Promise<T>): Promise<T | undefined> {
  busy.value = true
  error.value = null
  notice.value = null
  try {
    return await action()
  } catch (e) {
    error.value = toProblemDetail(e).detail ?? t('admin.parcours.errors.operation')
    return undefined
  } finally {
    busy.value = false
  }
}

async function save() {
  const saved = await run(() => saveParcours(key.value.trim(), label.value.trim(), cleaned(definition.value), isNew.value ? null : version.value))
  if (saved) {
    isNew.value = false
    version.value = saved.version
    definition.value = saved.definition
    snapshot()
    notice.value = t('admin.parcours.saved', { version: saved.version })
    await refresh()
  }
}

async function preview() {
  const r = await run(() => previewParcours(key.value.trim(), label.value.trim(), cleaned(definition.value)))
  if (r) result.value = r
}

async function compile(dryRun: boolean) {
  if (isNew.value || version.value === null) {
    error.value = t('admin.parcours.errors.saveFirst')
    return
  }
  if (dirty.value) {
    error.value = t('admin.parcours.errors.saveChanges')
    return
  }
  const r = await run(() => compileParcours(key.value, dryRun, replaceDraft.value))
  if (r) {
    result.value = r
    notice.value = dryRun ? t('admin.parcours.validNothingWritten') : t('admin.parcours.draftDeposited')
    if (!dryRun) await refresh()
  }
}

async function remove() {
  if (!window.confirm(t('admin.parcours.confirmDelete', { key: key.value }))) return
  const done = await run(async () => {
    await deleteParcours(key.value, version.value)
    return true
  })
  if (done) {
    editing.value = false
    await refresh()
  }
}

onMounted(refresh)
</script>

<template>
  <section class="parcours" data-testid="parcours-view">
    <h1>{{ t('admin.parcours.title') }}</h1>
    <i18n-t keypath="admin.parcours.hint" tag="p" class="parcours__hint">
      <template #draft><strong>{{ t('admin.parcours.hintDraft') }}</strong></template>
      <template #link><RouterLink to="/admin/drafts">{{ t('admin.parcours.hintLink') }}</RouterLink></template>
    </i18n-t>
    <p v-if="error" class="error" role="alert" data-testid="parcours-error">{{ error }}</p>
    <p v-if="notice" class="parcours__notice" role="status" data-testid="parcours-notice">{{ notice }}</p>

    <div v-if="!editing">
      <button type="button" data-testid="parcours-new" @click="fresh">{{ t('admin.parcours.new') }}</button>
      <p v-if="items.length === 0" data-testid="parcours-empty">{{ t('admin.parcours.empty') }}</p>
      <table v-else class="parcours__list">
        <thead><tr><th>{{ t('admin.parcours.key') }}</th><th>{{ t('admin.parcours.label') }}</th><th>{{ t('admin.parcours.stepsCount') }}</th><th>{{ t('admin.parcours.version') }}</th><th>{{ t('admin.parcours.lastCompiled') }}</th><th /></tr></thead>
        <tbody>
          <tr v-for="p in items" :key="p.key" data-testid="parcours-row">
            <td>{{ p.key }}</td><td>{{ p.label }}</td><td>{{ p.steps }}</td><td>{{ p.version }}</td>
            <td>{{ p.lastCompiledAt ?? '—' }}</td>
            <td><button type="button" :data-testid="`parcours-open-${p.key}`" @click="open(p.key)">{{ t('admin.parcours.open') }}</button></td>
          </tr>
        </tbody>
      </table>
    </div>

    <form v-else class="parcours__editor" data-testid="parcours-editor" @submit.prevent="save">
      <div class="parcours__head">
        <label>{{ t('admin.parcours.processKey') }}
          <input v-model="key" :disabled="!isNew" required pattern="[A-Za-z][A-Za-z0-9_-]*" data-testid="parcours-key" />
        </label>
        <label>{{ t('admin.parcours.label') }} <input v-model="label" required data-testid="parcours-label" /></label>
        <label>{{ t('admin.parcours.dossierType') }}
          <select v-model="definition.dossierTypeCode" data-testid="parcours-dossier-type" @change="onTypeChange">
            <option :value="null">{{ t('admin.parcours.noDossierType') }}</option>
            <option v-if="definition.dossierTypeCode && !selectedType" :value="definition.dossierTypeCode">{{ definition.dossierTypeCode }} ⚠</option>
            <option v-for="d in dossierTypes" :key="d.code" :value="d.code">{{ d.label }} ({{ d.code }})</option>
          </select>
        </label>
      </div>
      <p v-if="!definition.dossierTypeCode" class="parcours__hint">{{ t('admin.parcours.dossierTypeHint') }}</p>
      <p v-else-if="!selectedType && dossierTypes.length" class="parcours__warn" data-testid="parcours-type-unknown">
        {{ t('admin.parcours.dossierTypeUnknown', { code: definition.dossierTypeCode }) }}
      </p>
      <p v-else-if="typeWorkflowMismatch" class="parcours__warn" data-testid="parcours-type-mismatch">
        {{ t('admin.parcours.dossierTypeMismatch', { type: selectedType?.label, workflow: typeWorkflowMismatch, key: key.trim() }) }}
      </p>

      <fieldset>
        <legend>{{ t('admin.parcours.statuses') }}</legend>
        <div v-for="(s, i) in definition.statuses" :key="i" class="parcours__row">
          <input v-model="s.code" :aria-label="t('admin.parcours.statusCode')" />
          <input v-model="s.label" :aria-label="t('admin.parcours.statusLabel')" />
          <label><input v-model="s.initial" type="radio" name="initial" :value="true" :checked="s.initial"
            @change="definition.statuses.forEach((o, j) => (o.initial = j === i))" /> {{ t('admin.parcours.initial') }}</label>
          <select v-model="s.outcome" :aria-label="t('admin.parcours.outcome')">
            <option value="NONE">{{ t('admin.parcours.outcomes.NONE') }}</option><option value="COMPLETED">{{ t('admin.parcours.outcomes.COMPLETED') }}</option><option value="CANCELLED">{{ t('admin.parcours.outcomes.CANCELLED') }}</option>
          </select>
          <button type="button" :aria-label="t('admin.parcours.removeStatus')" @click="definition.statuses.splice(i, 1)">✕</button>
        </div>
        <button type="button" @click="definition.statuses.push({ code: '', label: '', initial: false, outcome: 'NONE' })">{{ t('admin.parcours.addStatus') }}</button>
      </fieldset>

      <fieldset>
        <legend>{{ t('admin.parcours.dossier') }}</legend>
        <label v-for="d in DOSSIER_STATUSES" :key="d">
          <input v-model="definition.allowedDossierStatuses" type="checkbox" :value="d" /> {{ d }}
        </label>
        <label>{{ t('admin.parcours.onStart') }}
          <select v-model="definition.onStartDossierStatus">
            <option :value="null">{{ t('admin.parcours.unchanged') }}</option>
            <option v-for="d in DOSSIER_STATUSES" :key="d" :value="d">{{ d }}</option>
          </select>
        </label>
      </fieldset>

      <ParcoursStepsEditor v-model:definition="definition" :selected-type="selectedType" />

      <div class="parcours__actions">
        <button type="submit" :disabled="busy" data-testid="parcours-save">{{ t('admin.parcours.save') }}</button>
        <button type="button" :disabled="busy" data-testid="parcours-preview" @click="preview">{{ t('admin.parcours.preview') }}</button>
        <button type="button" :disabled="busy || isNew || dirty" data-testid="parcours-validate" @click="compile(true)">{{ t('admin.parcours.validate') }}</button>
        <button type="button" :disabled="busy || isNew || dirty" data-testid="parcours-compile" @click="compile(false)">{{ t('admin.parcours.compile') }}</button>
        <label class="parcours__replace"><input v-model="replaceDraft" type="checkbox" data-testid="parcours-replace" /> {{ t('admin.parcours.replace') }}</label>
        <button type="button" :disabled="busy || isNew" data-testid="parcours-delete" @click="remove">{{ t('admin.parcours.delete') }}</button>
        <button type="button" @click="editing = false">{{ t('admin.parcours.close') }}</button>
      </div>

      <section v-if="result" class="parcours__result" data-testid="parcours-result">
        <p v-if="result.draftWritten" data-testid="parcours-draft-link">
          {{ t('admin.parcours.draftWritten') }}<span v-if="result.replacedExistingDraft"> {{ t('admin.parcours.replacesDraft') }}</span> :
          <RouterLink to="/admin/drafts">{{ t('admin.parcours.reviewDrafts') }}</RouterLink>
        </p>
        <p v-if="result.problem" class="error" role="alert" data-testid="parcours-problem">
          {{ t('admin.parcours.problem', { problem: result.problem }) }}
        </p>
        <ul v-if="result.warnings.length" data-testid="parcours-warnings">
          <li v-for="w in result.warnings" :key="w">{{ w }}</li>
        </ul>
        <BpmnCanvas :bpmn-xml="result.xml" class="parcours__diagram" data-testid="parcours-diagram" />
        <details><summary>{{ t('admin.parcours.bpmnSummary', { sha: result.sha256.slice(0, 12) }) }}</summary><pre data-testid="parcours-xml">{{ result.xml }}</pre></details>
      </section>
    </form>
  </section>
</template>

<style scoped>
.parcours__row { display: flex; gap: 0.5rem; align-items: center; flex-wrap: wrap; margin-bottom: 0.4rem; }
.parcours__actions { display: flex; gap: 0.5rem; flex-wrap: wrap; margin: 1rem 0; }
.parcours__hint { color: var(--color-text-muted, #555); }
.parcours__result pre { overflow: auto; max-height: 24rem; }
.parcours__diagram { height: 28rem; margin: 0.6rem 0; }
fieldset > label { margin-right: 0.8rem; }
.parcours__head { display: flex; gap: 1rem; flex-wrap: wrap; align-items: flex-end; }
.parcours__warn { color: #8a4b08; background: #fff4e5; padding: 0.4rem 0.6rem; border-radius: 4px; }
</style>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { RouterLink } from 'vue-router'
import { getDossierTypeReadiness, listAllDossierTypes, updateDossierType, type DossierTypeReadiness } from '@/api/dossierTypes'
import { listPendingDrafts, publishDraft, type PendingDraft } from '@/api/drafts'
import { compileParcours, previewParcours, type CompileResult } from '@/api/parcours'
import { toProblemDetail } from '@/api/http'
import type { DossierType } from '@/api/types'
import BpmnCanvas from '@/components/workflow/BpmnCanvas.vue'
import { fixLink } from '../readinessLinks'
import { readProcess, type TypeProcess } from './useProcess'

/** §186 — étape 4 : relecture, publication du processus puis activation du type, seulement si rien d'autre ne bloque. */
const props = defineProps<{ type: DossierType }>()
const emit = defineEmits<{ saved: [DossierType] }>()
const { t } = useI18n()

const process = ref<TypeProcess | null>(null)
const preview = ref<CompileResult | null>(null)
const draft = ref<PendingDraft | null>(null)
const report = ref<DossierTypeReadiness | null>(null)
const confirmed = ref(false)
const inService = ref(false)
/** Les autres types qui démarrent le même processus : publier le change aussi pour eux. */
const sharedWith = ref<string[]>([])
const error = ref<string | null>(null)
const busy = ref(false)

/** Publier par-dessus un processus différent ou un brouillon d'autrui perd quelque chose : on le fait confirmer. */
const replaces = computed(() => !!process.value?.deployedXml && !!preview.value && process.value.deployedXml !== preview.value.xml)
const needsConfirmation = computed(() => replaces.value || !!draft.value || (!!preview.value && sharedWith.value.length > 0))
const hasProcess = computed(() => !!process.value && (!!process.value.parcours || process.value.external))
const canLaunch = computed(() =>
  !busy.value && hasProcess.value && !preview.value?.problem && (!needsConfirmation.value || confirmed.value))

async function load() {
  const key = props.type.workflowKey
  process.value = await readProcess(key)
  const parcours = process.value.parcours
  preview.value = parcours ? await previewParcours(key, parcours.label, parcours.definition) : null
  draft.value = parcours ? ((await listPendingDrafts()).find((d) => d.type === 'BPMN' && d.key === key) ?? null) : null
  sharedWith.value = (await listAllDossierTypes())
    .filter((other) => other.workflowKey === key && other.code !== props.type.code)
    .map((other) => other.label)
  confirmed.value = false
}

function shared(): string {
  return sharedWith.value.join(', ')
}

function fail(err: unknown) {
  error.value = toProblemDetail(err).detail ?? t('admin.setup.launch.error')
}

async function publish() {
  const parcours = process.value?.parcours
  if (!parcours) return
  const compiled = await compileParcours(parcours.key, false, !!draft.value)
  await publishDraft('BPMN', parcours.key, compiled.draftUpdatedAt as string)
}

async function launch() {
  busy.value = true
  error.value = null
  inService.value = false
  report.value = null
  try {
    await publish()
    const found = await getDossierTypeReadiness(props.type.code)
    const blocked = found.findings.some((f) => f.severity === 'BLOCKER' && f.check !== 'TYPE_INACTIVE')
    if (blocked) {
      report.value = found
    } else {
      emit('saved', await updateDossierType(props.type.code, { active: true }))
      inService.value = true
      report.value = await getDossierTypeReadiness(props.type.code)
    }
  } catch (err) {
    fail(err)
  } finally {
    // Après un échec, un brouillon peut être resté en attente : il faut le voir pour réessayer.
    await load().catch(fail)
    busy.value = false
  }
}

onMounted(() => load().catch(fail))
</script>

<template>
  <div data-testid="setup-launch">
    <p v-if="error" class="error" role="alert" data-testid="setup-error">{{ error }}</p>
    <p v-if="process && !hasProcess" data-testid="setup-no-process">{{ t('admin.setup.launch.noProcess') }}</p>
    <p v-if="process?.external">{{ t('admin.setup.launch.external') }}</p>

    <template v-if="preview">
      <p>{{ t('admin.setup.launch.help') }}</p>
      <p v-if="preview.problem" class="error" role="alert">{{ t('admin.parcours.problem', { problem: preview.problem }) }}</p>
      <ul v-if="preview.warnings.length">
        <li v-for="warning in preview.warnings" :key="warning">{{ warning }}</li>
      </ul>
      <BpmnCanvas :bpmn-xml="preview.xml" class="diagram" />
    </template>

    <div v-if="needsConfirmation" class="warn" data-testid="setup-replace">
      <p v-if="replaces">{{ t('admin.setup.launch.replaces') }}</p>
      <p v-if="draft">{{ t('admin.setup.launch.pendingDraft', { author: draft.author }) }}</p>
      <p v-if="preview && sharedWith.length">{{ t('admin.setup.launch.shared', { types: shared() }) }}</p>
      <label><input v-model="confirmed" type="checkbox" data-testid="setup-confirm" /> {{ t('admin.setup.launch.confirm') }}</label>
    </div>

    <button type="button" :disabled="!canLaunch" data-testid="setup-go" @click="launch">{{ t('admin.setup.launch.go') }}</button>

    <p v-if="inService" role="status" data-testid="setup-done">
      {{ t('admin.setup.launch.done') }}
      <RouterLink :to="{ path: '/dossiers/new', query: { type: type.code, trial: '1' } }" data-testid="setup-try">
        {{ t('admin.setup.launch.try') }}
      </RouterLink>
    </p>
    <p v-else-if="report" role="status" data-testid="setup-blocked">{{ t('admin.setup.launch.blocked') }}</p>
    <ul v-if="report?.findings.length" data-testid="setup-findings">
      <li v-for="(finding, index) in report.findings.filter((f) => inService || f.check !== 'TYPE_INACTIVE')" :key="index">
        {{ t(`admin.readiness.severities.${finding.severity}`) }} :
        {{ t(`admin.readiness.checks.${finding.check}`, { value: finding.value ?? '' }) }}
        <span v-if="finding.stepName">({{ finding.stepName }})</span>
        <RouterLink v-if="fixLink(finding, report.workflowKey)" :to="fixLink(finding, report.workflowKey)!">
          {{ t('admin.readiness.fix') }}
        </RouterLink>
      </li>
    </ul>
    <RouterLink :to="`/admin/dossier-types/${encodeURIComponent(type.code)}/readiness`">
      {{ t('admin.setup.launch.report') }}
    </RouterLink>
  </div>
</template>

<style scoped>
.warn { color: #8a4b08; }
.diagram { height: 24rem; margin: 0.6rem 0; }
</style>

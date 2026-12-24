<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { onBeforeRouteLeave, onBeforeRouteUpdate, RouterLink, useRoute, useRouter } from 'vue-router'
import { listAllDossierTypes } from '@/api/dossierTypes'
import { toProblemDetail } from '@/api/http'
import type { DossierType } from '@/api/types'
import SetupActorsStep from './SetupActorsStep.vue'
import SetupConnectionPanel from './SetupConnectionPanel.vue'
import SetupDocumentPanel from './SetupDocumentPanel.vue'
import SetupDossierStep from './SetupDossierStep.vue'
import SetupFollowUpStep from './SetupFollowUpStep.vue'
import SetupLaunchStep from './SetupLaunchStep.vue'
import SetupNotificationPanel from './SetupNotificationPanel.vue'
import SetupStepsStep from './SetupStepsStep.vue'

/**
 * §187 — assistant de mise en service. Il n'a pas d'état propre : on le reprend par l'adresse du type, et chaque
 * étape relit ce qui existe. Il n'écrit que par les API des écrans existants.
 */
const STEPS = ['dossier', 'actors', 'connections', 'documents', 'notifications', 'steps', 'followUp', 'launch'] as const
type Step = (typeof STEPS)[number]

/** Les étapes où l'on rédige : leur saisie survit au changement d'onglet. Les autres se relisent à chaque fois. */
const KEPT = ['SetupDossierStep', 'SetupStepsStep', 'SetupDocumentPanel', 'SetupNotificationPanel']
/** Étapes sans bouton propre pour continuer, avec l'étape qui suit. */
const FOLLOWING: Partial<Record<Step, Step>> = { connections: 'documents', documents: 'notifications', notifications: 'steps' }

const { t } = useI18n()
const route = useRoute()
const router = useRouter()

const types = ref<DossierType[]>([])
const type = ref<DossierType | null>(null)
const current = ref<Step>('dossier')
const loading = ref(true)
const error = ref<string | null>(null)
/** Des étapes modifiées et pas encore enregistrées : la mise en service ne les publierait pas. */
const unsaved = ref(false)

const routeCode = () => String(route.params.code || '')

watch(routeCode, async (code) => {
  // Le type qu'on vient de créer est déjà là : l'adresse ne fait que le suivre.
  if (code && code === type.value?.code) return
  loading.value = true
  error.value = null
  type.value = null
  current.value = 'dossier'
  unsaved.value = false
  try {
    types.value = await listAllDossierTypes()
    if (code !== routeCode()) return
    type.value = types.value.find((d) => d.code === code) ?? null
    if (code && !type.value) error.value = t('admin.setup.unknownType', { code })
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.setup.loadError')
  } finally {
    loading.value = false
  }
}, { immediate: true })

const mayLeave = () => !unsaved.value || window.confirm(t('admin.setup.leave'))
onBeforeRouteLeave(mayLeave)
onBeforeRouteUpdate((to) => String(to.params.code || '') === routeCode() || mayLeave())
function beforeUnload(event: BeforeUnloadEvent) {
  if (unsaved.value) event.preventDefault()
}
window.addEventListener('beforeunload', beforeUnload)
onBeforeUnmount(() => window.removeEventListener('beforeunload', beforeUnload))

async function dossierSaved(saved: DossierType) {
  type.value = saved
  current.value = 'actors'
  await router.replace(`/admin/setup/${encodeURIComponent(saved.code)}`)
}
</script>

<template>
  <section class="setup" data-testid="setup-wizard">
    <h1>{{ t('admin.setup.title') }}</h1>
    <p>{{ t('admin.setup.intro') }}</p>
    <p v-if="error" class="error" role="alert" data-testid="setup-error">{{ error }}</p>

    <ol class="setup__steps">
      <li v-for="step in STEPS" :key="step">
        <button type="button" :disabled="!type && step !== 'dossier'" :aria-current="current === step ? 'step' : undefined"
          :data-testid="`setup-tab-${step}`" @click="current = step">
          {{ t(`admin.setup.tabs.${step}`) }}
        </button>
      </li>
    </ol>

    <template v-if="!loading && (type || !routeCode())">
      <KeepAlive :include="KEPT">
        <SetupDossierStep v-if="current === 'dossier'" :type="type" @saved="dossierSaved" />
        <SetupActorsStep v-else-if="current === 'actors'" :type="type!" @next="current = 'connections'" />
        <SetupConnectionPanel v-else-if="current === 'connections'" :type="type!" />
        <SetupDocumentPanel v-else-if="current === 'documents'" :type="type!" />
        <SetupNotificationPanel v-else-if="current === 'notifications'" :type="type!" />
        <SetupStepsStep v-else-if="current === 'steps'" :type="type!" @unsaved="unsaved = $event" @next="current = 'followUp'" />
        <SetupFollowUpStep v-else-if="current === 'followUp'" :type="type!" @saved="type = $event" @next="current = 'launch'" />
        <SetupLaunchStep v-else :type="type!" :unsaved="unsaved" @saved="type = $event" />
      </KeepAlive>
      <button v-if="FOLLOWING[current]" type="button" data-testid="setup-next" @click="current = FOLLOWING[current]!">
        {{ t('admin.setup.continue') }}
      </button>

      <section v-if="!type && types.length" data-testid="setup-resume">
        <h2>{{ t('admin.setup.resume') }}</h2>
        <ul>
          <li v-for="d in types" :key="d.code">
            <RouterLink :to="`/admin/setup/${encodeURIComponent(d.code)}`">{{ d.label }} ({{ d.code }})</RouterLink>
          </li>
        </ul>
      </section>
    </template>
  </section>
</template>

<style scoped>
.setup__steps { display: flex; gap: 0.5rem; flex-wrap: wrap; padding: 0; list-style: none; }
.setup :deep(label) { display: inline-flex; gap: 0.4rem; align-items: center; margin: 0 1rem 0.5rem 0; }
.setup__steps [aria-current='step'] { font-weight: 700; }
</style>

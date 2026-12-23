<script setup lang="ts">
import { ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { getDossierTypeReadiness, type DossierTypeReadiness, type ReadinessFinding } from '@/api/dossierTypes'
import { toProblemDetail } from '@/api/http'
import { fixLink } from './readinessLinks'

const { t } = useI18n()
const route = useRoute()
const report = ref<DossierTypeReadiness | null>(null)
const error = ref<string | null>(null)
const loading = ref(false)

async function load() {
  const code = String(route.params.code)
  loading.value = true
  error.value = null
  try {
    const result = await getDossierTypeReadiness(code)
    // La route a pu changer de type pendant le chargement.
    if (code === String(route.params.code)) report.value = result
  } catch (err) {
    report.value = null
    error.value = toProblemDetail(err).detail ?? t('admin.readiness.loadError')
  } finally {
    loading.value = false
  }
}

function message(finding: ReadinessFinding): string {
  return t(`admin.readiness.checks.${finding.check}`, { value: finding.value ?? '' })
}

function kind(finding: ReadinessFinding): string {
  return finding.source ? t(`admin.readiness.sources.${finding.source}`) : ''
}

watch(() => route.params.code, load, { immediate: true })
</script>

<template>
  <section class="readiness">
    <p><RouterLink to="/admin/dossier-types">{{ t('admin.readiness.back') }}</RouterLink></p>
    <h1>{{ t('admin.readiness.title', { code: String(route.params.code) }) }}</h1>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <button type="button" data-testid="readiness-reload" :disabled="loading" @click="load">
      {{ t('admin.readiness.reload') }}
    </button>
    <template v-if="report">
      <p data-testid="readiness-status" role="status">
        {{ report.ready ? t('admin.readiness.ready') : t('admin.readiness.notReady') }}
      </p>
      <table v-if="report.findings.length">
        <thead>
          <tr>
            <th>{{ t('admin.readiness.severity') }}</th>
            <th>{{ t('admin.readiness.finding') }}</th>
            <th>{{ t('admin.readiness.step') }}</th>
            <th />
          </tr>
        </thead>
        <tbody>
          <tr v-for="(finding, index) in report.findings" :key="index" data-testid="readiness-finding">
            <td>{{ t(`admin.readiness.severities.${finding.severity}`) }}</td>
            <td>
              {{ message(finding) }}
              <small v-if="finding.source">({{ kind(finding) }})</small>
            </td>
            <td>{{ finding.stepName }}</td>
            <td>
              <RouterLink v-if="fixLink(finding, report.workflowKey)" :to="fixLink(finding, report.workflowKey)!">
                {{ t('admin.readiness.fix') }}
              </RouterLink>
            </td>
          </tr>
        </tbody>
      </table>
    </template>
  </section>
</template>

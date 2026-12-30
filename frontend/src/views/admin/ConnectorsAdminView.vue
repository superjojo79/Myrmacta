<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import { computed, ref, watch } from 'vue'
import { useLocale } from '@/i18n'
import {
  createConnector,
  deleteConnector,
  getConnector,
  listConnectorDefinitions,
  listConnectors,
  listEboxFailures,
  updateConnector,
  type ConnectorDefinition,
  type EboxFailure,
} from '@/api/admin'
import type { Connector, PartitionCheck } from '@/api/types'
import { apiContextPath, toProblemDetail } from '@/api/http'
import AdminPager from '@/components/admin/AdminPager.vue'
import ConnectorConfigForm from '@/components/connectors/ConnectorConfigForm.vue'
import ConnectorIngressUrl from '@/components/connectors/ConnectorIngressUrl.vue'
import {
  configFromFormValues,
  defaultsFromSchema,
  formValuesFromConfig,
  ingressUrlFor,
  invalidJsonFields,
  schemaOf,
  type FormValues,
} from '@/components/connectors/connectorConfig'
import { useAdminListQuery } from '@/composables/useAdminListQuery'

const { t } = useI18n()
const { locale } = useLocale()
const { page, size } = useAdminListQuery()
const connectors = ref<Connector[]>([])
const totalPages = ref(0)
const definitions = ref<ConnectorDefinition[]>([])
const error = ref<string | null>(null)
const failuresOpen = ref<string | null>(null)
const failures = ref<Record<string, EboxFailure[]>>({})
const failuresError = ref<string | null>(null)
const form = ref({
  name: '',
  connectorType: '',
  enabled: true,
  configJson: '{}',
})
const configValues = ref<FormValues>({})
const editingId = ref<string | null>(null)
const editing = computed(() => editingId.value !== null)

const catalogueLoaded = computed(() => definitions.value.length > 0)
/** Les types du catalogue, séparés (sans séparateur, leurs noms se collaient). */
const catalogueTypes = computed(() => definitions.value.map((def) => def.label || def.type).join(' · '))
const activeSchema = computed(() => schemaOf(definitions.value, form.value.connectorType))

watch(
  () => form.value.connectorType,
  (type) => {
    if (!catalogueLoaded.value || editingId.value !== null) {
      return
    }
    configValues.value = defaultsFromSchema(schemaOf(definitions.value, type))
  },
)

async function refresh() {
  const [result, defs] = await Promise.all([
    listConnectors({ page: page.value, size: size.value }),
    listConnectorDefinitions(),
  ])
  connectors.value = result.content
  totalPages.value = result.totalPages
  definitions.value = defs
  if (!form.value.connectorType && definitions.value[0]) {
    form.value.connectorType = definitions.value[0].type
  }
}

watch(
  [page, size, locale],
  () => {
    void refresh().catch((err) => {
      error.value = toProblemDetail(err).detail ?? t('admin.connectors.errors.load')
    })
  },
  { immediate: true },
)

async function showFailures(id: string) {
  if (failuresOpen.value === id) {
    failuresOpen.value = null
    return
  }
  failuresError.value = null
  try {
    failures.value = { ...failures.value, [id]: await listEboxFailures(id) }
    failuresOpen.value = id
  } catch (err) {
    failuresError.value = toProblemDetail(err).detail ?? t('admin.connectors.errors.failures')
  }
}

function resetForm() {
  editingId.value = null
  form.value = {
    name: '',
    connectorType: definitions.value[0]?.type ?? '',
    enabled: true,
    configJson: '{}',
  }
  configValues.value = defaultsFromSchema(schemaOf(definitions.value, form.value.connectorType))
}

// TODO §198 (D-CONN-EDIT-REOPEN) : rouvrir une instance existante (écart assumé à D-SCOPE-CREATE, §59).
async function edit(connector: Connector) {
  error.value = null
  try {
    const loaded = await getConnector(connector.id)
    editingId.value = loaded.id
    form.value = {
      name: loaded.name,
      connectorType: loaded.connectorType,
      enabled: loaded.enabled,
      configJson: '{}',
    }
    if (catalogueLoaded.value) {
      configValues.value = formValuesFromConfig(
        schemaOf(definitions.value, loaded.connectorType),
        loaded.config,
      )
    } else {
      configValues.value = {}
      form.value.configJson = JSON.stringify(loaded.config ?? {}, null, 2)
    }
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.connectors.errors.load')
  }
}

function cancelEdit() {
  error.value = null
  resetForm()
}

async function save() {
  const wasEditing = editingId.value !== null
  try {
    if (
      catalogueLoaded.value &&
      invalidJsonFields(activeSchema.value, configValues.value).length > 0
    ) {
      return
    }
    const config = catalogueLoaded.value
      ? configFromFormValues(activeSchema.value, configValues.value, wasEditing)
      : (JSON.parse(form.value.configJson) as Record<string, unknown>)
    if (editingId.value !== null) {
      await updateConnector(editingId.value, { name: form.value.name, config })
    } else {
      await createConnector({
        name: form.value.name,
        connectorType: form.value.connectorType,
        enabled: form.value.enabled,
        config,
      })
    }
    resetForm()
    await refresh()
  } catch (err) {
    error.value =
      toProblemDetail(err).detail ??
      t(wasEditing ? 'admin.connectors.errors.update' : 'admin.connectors.errors.create')
  }
}

async function toggle(connector: Connector) {
  await updateConnector(connector.id, { enabled: !connector.enabled })
  await refresh()
}

async function remove(connector: Connector) {
  await deleteConnector(connector.id)
  await refresh()
}

function ingressOf(connector: Connector) {
  return ingressUrlFor(connector, globalThis.location.origin, apiContextPath())
}

function partitionNotice(check: PartitionCheck | null): string | null {
  if (!check) {
    return null
  }
  if (check.code === 'MISSING') {
    return t('admin.connectors.partitionMissing', { names: check.detail })
  }
  if (check.code === 'FORBIDDEN') {
    return t('admin.connectors.partitionForbidden')
  }
  return null
}

const listedConnectors = computed(() =>
  connectors.value.map((connector) => ({
    connector,
    ingress: ingressOf(connector),
    partitionNotice: partitionNotice(connector.partitionCheck ?? null),
  })),
)

</script>

<template>
  <section>
    <h1>{{ t('admin.connectors.title') }}</h1>
    <p v-if="error" class="error">{{ error }}</p>
    <p v-if="failuresError" class="error">{{ failuresError }}</p>
    <p v-if="definitions.length" class="defs">
      {{ t('admin.connectors.catalogTypes') }}
      {{ catalogueTypes }}
    </p>
    <form class="admin-form" data-testid="connector-create-form" @submit.prevent="save">
      <h2 data-testid="connector-form-title">
        {{ t(editing ? 'admin.connectors.editTitle' : 'admin.connectors.createTitle') }}
      </h2>
      <input v-model="form.name" :placeholder="t('admin.connectors.namePlaceholder')" required />
      <select
        v-if="definitions.length"
        v-model="form.connectorType"
        data-testid="connector-type"
        :disabled="editing"
      >
        <option v-for="def in definitions" :key="def.type" :value="def.type">
          {{ def.label || def.type }}
        </option>
      </select>
      <input
        v-else
        v-model="form.connectorType"
        :placeholder="t('admin.connectors.typePlaceholder')"
        :disabled="editing"
        required
      />
      <ConnectorConfigForm
        v-if="catalogueLoaded"
        v-model="configValues"
        :schema="activeSchema"
      />
      <p
        v-if="catalogueLoaded && activeSchema.length === 0"
        data-testid="connector-config-empty"
        class="empty-config"
      >
        {{ t('admin.connectors.noConfig') }}
      </p>
      <textarea
        v-if="!catalogueLoaded"
        v-model="form.configJson"
        rows="3"
        data-testid="connector-config-json-fallback"
      />
      <button type="submit">
        {{ t(editing ? 'admin.connectors.save' : 'admin.connectors.create') }}
      </button>
      <button
        v-if="editing"
        type="button"
        data-testid="connector-cancel-edit"
        @click="cancelEdit"
      >
        {{ t('admin.connectors.cancel') }}
      </button>
    </form>
    <ul data-testid="connector-list">
      <li v-for="{ connector: c, ingress, partitionNotice: notice } in listedConnectors" :key="c.id">
        <div>
          <strong>{{ c.name }}</strong> ({{ c.connectorType }}) — {{ c.enabled ? t('admin.connectors.enabled') : t('admin.connectors.disabled') }}
          <span v-if="Object.keys(c.secretConfigured || {}).length" class="secrets">
            {{ t('admin.connectors.secrets', { names: Object.keys(c.secretConfigured).join(', ') }) }}
          </span>
          <p v-if="notice" class="partition-check" data-testid="ebox-partition-check">
            {{ notice }}
          </p>
          <ConnectorIngressUrl v-if="ingress" :kind="ingress.kind" :url="ingress.url" />
        </div>
        <div>
          <button v-if="c.connectorType === 'ebox-inbound'" type="button" @click="showFailures(c.id)">
            {{ t('admin.connectors.failures') }}
          </button>
          <button type="button" @click="toggle(c)">{{ t('admin.connectors.toggle') }}</button>
          <button type="button" @click="remove(c)">{{ t('admin.connectors.remove') }}</button>
          <button
            type="button"
            :data-testid="`connector-edit-${c.id}`"
            @click="edit(c)"
          >
            {{ t('admin.connectors.edit') }}
          </button>
        </div>
        <ul v-if="failuresOpen === c.id" class="ebox-failures" data-testid="ebox-failures">
          <li v-if="(failures[c.id] ?? []).length === 0">{{ t('admin.connectors.noFailures') }}</li>
          <li v-for="failure in failures[c.id] ?? []" :key="`${failure.registryId}/${failure.messageId}`">
            {{
              t('admin.connectors.failureLine', {
                message: failure.messageId,
                registry: failure.registryId,
                count: failure.failureCount,
                reason: failure.reason,
              })
            }}
          </li>
        </ul>
      </li>
    </ul>
    <AdminPager v-model="page" :total-pages="totalPages" />
  </section>
</template>

<style scoped>
.admin-form {
  display: grid;
  gap: 0.5rem;
  max-width: 520px;
}
ul {
  list-style: none;
  padding: 0;
}
li {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 1rem;
  padding: 0.6rem 0;
  border-bottom: 1px solid #ddd;
}
.ebox-failures {
  flex: 1 0 100%;
  margin: 0;
}
.secrets {
  display: block;
  font-size: 0.85rem;
  opacity: 0.7;
}
.partition-check {
  margin: 0.25rem 0 0;
  color: #c92a2a;
}
.defs {
  font-size: 0.9rem;
  opacity: 0.8;
}
.error {
  color: #c92a2a;
}
.empty-config {
  font-size: 0.9rem;
  opacity: 0.8;
  margin: 0;
}
</style>

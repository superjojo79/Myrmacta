<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { RouterLink } from 'vue-router'
import { createConnector, listConnectorDefinitions, listConnectors, type ConnectorDefinition } from '@/api/admin'
import { toProblemDetail } from '@/api/http'
import { listAllPages } from '@/api/page'
import type { Connector, DossierType } from '@/api/types'
import ConnectorConfigForm from '@/components/connectors/ConnectorConfigForm.vue'
import { configFromFormValues, defaultsFromSchema, invalidJsonFields, schemaOf, type FormValues } from '@/components/connectors/connectorConfig'

/**
 * §189 — création sur place d'une connexion, par l'API des connecteurs. Les secrets restent dans la mémoire de ce
 * composant le temps de la saisie : ni adresse, ni stockage du navigateur, et le serveur ne les renvoie jamais.
 */
const props = defineProps<{ type: DossierType }>()
const emit = defineEmits<{ created: [id: string] }>()
const { t } = useI18n()

const connectors = ref<Connector[]>([])
const definitions = ref<ConnectorDefinition[]>([])
const name = ref('')
const connectorType = ref('')
const values = ref<FormValues>({})
const error = ref<string | null>(null)
const notice = ref<string | null>(null)
const busy = ref(false)

const schema = computed(() => schemaOf(definitions.value, connectorType.value))
const inbound = computed(() => schema.value.some((field) => field.name === 'processKey'))

/** Une connexion entrante démarre le processus du type qu'on met en service : sa clé n'est affichée nulle part ailleurs. */
function initialValues(): FormValues {
  const values = defaultsFromSchema(schema.value)
  const known: Record<string, string> = { processKey: props.type.workflowKey, dossierTypeCode: props.type.code }
  for (const [name, value] of Object.entries(known)) {
    if (name in values) values[name] = value
  }
  return values
}

/** Un changement de type vide le formulaire : un secret saisi pour un type ne part jamais avec un autre. */
function reset() {
  values.value = initialValues()
}
watch(connectorType, reset)

async function load() {
  connectors.value = await listAllPages((page, size) => listConnectors({ page, size }))
}

async function run(operation: () => Promise<void>) {
  error.value = null
  notice.value = null
  busy.value = true
  try {
    await operation()
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.setup.connections.error')
  } finally {
    busy.value = false
  }
}

function create() {
  return run(async () => {
    if (invalidJsonFields(schema.value, values.value).length > 0) {
      return
    }
    const created = await createConnector({
      name: name.value.trim(),
      connectorType: connectorType.value,
      config: configFromFormValues(schema.value, values.value),
    })
    notice.value = t('admin.setup.connections.created', { name: created.name })
    name.value = ''
    reset()
    emit('created', created.id)
    await load()
  })
}

onMounted(() =>
  run(async () => {
    definitions.value = await listConnectorDefinitions()
    connectorType.value = definitions.value[0]?.type ?? ''
    await load()
  }),
)
</script>

<template>
  <div data-testid="setup-connections">
    <p>
      {{ t('admin.setup.connections.help') }}
      <RouterLink to="/admin/connectors">{{ t('admin.setup.connections.all') }}</RouterLink>
    </p>
    <p v-if="error" class="error" role="alert" data-testid="setup-error">{{ error }}</p>
    <p v-if="notice" role="status">{{ notice }}</p>
    <ul v-if="connectors.length">
      <li v-for="c in connectors" :key="c.id">
        {{ c.name }} ({{ c.connectorType }}) — {{ c.enabled ? t('admin.connectors.enabled') : t('admin.connectors.disabled') }}
        <small v-if="Object.keys(c.secretConfigured ?? {}).length">
          {{ t('admin.connectors.secrets', { names: Object.keys(c.secretConfigured).join(', ') }) }}
        </small>
      </li>
    </ul>
    <form v-if="definitions.length" @submit.prevent="create">
      <label>{{ t('admin.setup.connections.name') }}
        <input v-model="name" required autocomplete="off" data-testid="setup-connection-name" />
      </label>
      <label>{{ t('admin.setup.connections.type') }}
        <select v-model="connectorType" data-testid="setup-connection-type">
          <option v-for="def in definitions" :key="def.type" :value="def.type">{{ def.label || def.type }}</option>
        </select>
      </label>
      <p v-if="inbound && !type.active" data-testid="setup-connection-inactive">{{ t('admin.setup.connections.inactive') }}</p>
      <ConnectorConfigForm v-model="values" :schema="schema" />
      <button type="submit" :disabled="busy" data-testid="setup-connection-create">{{ t('admin.setup.connections.create') }}</button>
    </form>
  </div>
</template>

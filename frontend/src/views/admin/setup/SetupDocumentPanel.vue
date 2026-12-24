<script setup lang="ts">
import { computed, onActivated, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { RouterLink } from 'vue-router'
import { createDocumentTemplate, listDocumentTemplates } from '@/api/admin'
import { toProblemDetail } from '@/api/http'
import { listAllPages } from '@/api/page'
import type { DocumentTemplate, DossierType } from '@/api/types'
import TemplatePreviewPanel from '@/components/document/TemplatePreviewPanel.vue'
import TemplateVisualEditor from '@/components/document/TemplateVisualEditor.vue'
import { firstFree, slugFrom } from './keys'

/** §187 — création sur place d'un modèle de document, en brouillon : il n'est activé qu'à la mise en service. */
defineProps<{ type: DossierType }>()
const emit = defineEmits<{ created: [key: string, locale: string, variant: string] }>()
const { t } = useI18n()

const templates = ref<DocumentTemplate[]>([])
/** Clé d'un modèle existant auquel ajouter une langue ou une variante ; vide pour un nouveau modèle. */
const existing = ref('')
const label = ref('')
const locale = ref('')
const variant = ref('')
const content = ref('<p>Contenu</p>')
const sampleVariables = ref<Record<string, unknown>>({})
const error = ref<string | null>(null)
const notice = ref<string | null>(null)
const busy = ref(false)

const known = computed(() => [...new Map(templates.value.map((tpl) => [tpl.templateKey, tpl.label || tpl.templateKey])).entries()])

async function load() {
  templates.value = await listAllPages((page, size) => listDocumentTemplates(undefined, false, { page, size }))
}

async function create() {
  error.value = null
  notice.value = null
  busy.value = true
  try {
    // Relu au moment de créer : une clé prise entre-temps ne doit pas recevoir une nouvelle version par mégarde.
    await load()
    const templateKey = existing.value || firstFree(slugFrom(label.value) || 'document', templates.value.map((tpl) => tpl.templateKey), '-')
    await createDocumentTemplate({
      templateKey,
      label: label.value.trim(),
      locale: locale.value.trim() || undefined,
      variantKey: variant.value.trim() || undefined,
      htmlContent: content.value,
    })
    const created = [templateKey, locale.value.trim(), variant.value.trim()] as const
    notice.value = t('admin.setup.documents.created', { label: label.value.trim() })
    existing.value = ''
    label.value = ''
    variant.value = ''
    content.value = '<p>Contenu</p>'
    await load()
    emit('created', ...created)
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.setup.documents.error')
  } finally {
    busy.value = false
  }
}

const refresh = () => load().catch((err) => (error.value = toProblemDetail(err).detail ?? t('admin.setup.documents.error')))
onMounted(refresh)
// La saisie est conservée d'un onglet à l'autre : au retour, seule la liste est relue.
let firstActivation = true
onActivated(() => {
  if (!firstActivation) refresh()
  firstActivation = false
})
</script>

<template>
  <div data-testid="setup-documents">
    <p>{{ t('admin.setup.documents.help') }} <RouterLink to="/admin/templates">{{ t('admin.setup.documents.all') }}</RouterLink></p>
    <p v-if="error" class="error" role="alert" data-testid="setup-error">{{ error }}</p>
    <p v-if="notice" role="status">{{ notice }}</p>
    <ul v-if="templates.length">
      <li v-for="tpl in templates" :key="tpl.id">
        {{ tpl.label || tpl.templateKey }} ({{ tpl.templateKey }}, v{{ tpl.version }}, {{ tpl.locale ?? '—' }}, {{ tpl.status }})
      </li>
    </ul>
    <form @submit.prevent="create">
      <label>{{ t('admin.setup.templates.existing') }}
        <select v-model="existing" data-testid="setup-document-existing">
          <option value="">{{ t('admin.setup.templates.new') }}</option>
          <option v-for="[key, name] in known" :key="key" :value="key">{{ name }} ({{ key }})</option>
        </select>
      </label>
      <label>{{ t('admin.setup.templates.label') }} <input v-model="label" required data-testid="setup-document-label" /></label>
      <label>{{ t('admin.setup.templates.locale') }} <input v-model="locale" maxlength="20" data-testid="setup-document-locale" /></label>
      <label>{{ t('admin.setup.templates.variant') }} <input v-model="variant" maxlength="100" data-testid="setup-document-variant" /></label>
      <TemplateVisualEditor v-model="content" :sample-variables="sampleVariables" :fields="type.fieldDefinitions" />
      <button type="submit" :disabled="busy" data-testid="setup-document-create">{{ t('admin.setup.documents.create') }}</button>
    </form>
    <TemplatePreviewPanel :html-content="content" :fields="type.fieldDefinitions" @update:variables="sampleVariables = $event" />
  </div>
</template>

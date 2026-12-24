<script setup lang="ts">
import { computed, onActivated, onMounted, ref, useTemplateRef } from 'vue'
import { useI18n } from 'vue-i18n'
import { RouterLink } from 'vue-router'
import {
  createNotificationTemplate,
  listNotificationTemplates,
  previewNotificationTemplate,
  type NotificationTemplate,
  type RenderedNotification,
} from '@/api/notificationTemplates'
import { toProblemDetail } from '@/api/http'
import { listAllPages } from '@/api/page'
import type { DossierType } from '@/api/types'
import VariableInsert from '@/components/expression/VariableInsert.vue'
import { withSampleFields } from '@/components/expression/variables'
import { notificationVariableGroups } from '@/components/notifications/variableGroups'
import { firstFree, slugFrom } from './keys'

/** §187 — création sur place d'un gabarit d'e-mail, en brouillon : il n'est activé qu'à la mise en service. */
const props = defineProps<{ type: DossierType }>()
const emit = defineEmits<{ created: [key: string, locale: string, variant: string] }>()
const { t } = useI18n()

const templates = ref<NotificationTemplate[]>([])
const existing = ref('')
const label = ref('')
const locale = ref('')
const variant = ref('')
const subject = ref('')
const textBody = ref('')
const htmlBody = ref('')
const preview = ref<RenderedNotification | null>(null)
const error = ref<string | null>(null)
const notice = ref<string | null>(null)
const busy = ref(false)
const subjectInput = useTemplateRef<HTMLInputElement>('subjectInput')
const textInput = useTemplateRef<HTMLTextAreaElement>('textInput')
const htmlInput = useTemplateRef<HTMLTextAreaElement>('htmlInput')

const groups = computed(() => notificationVariableGroups(t, props.type.fieldDefinitions))
const known = computed(() => [...new Map(templates.value.map((tpl) => [tpl.templateKey, tpl.label || tpl.templateKey])).entries()])

async function load() {
  templates.value = await listAllPages((page, size) => listNotificationTemplates({ page, size }))
}

async function run(operation: () => Promise<void>) {
  error.value = null
  notice.value = null
  busy.value = true
  try {
    await operation()
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.setup.notifications.error')
  } finally {
    busy.value = false
  }
}

/** Aperçu avec des valeurs d'exemple des champs du type ; rien n'est envoyé. */
function showPreview() {
  return run(async () => {
    preview.value = null
    preview.value = await previewNotificationTemplate({
      template: { subject: subject.value, textBody: textBody.value, htmlBody: htmlBody.value || null },
      model: {
        dossier: {
          reference: 'DOS-1',
          label: props.type.label,
          type: props.type.code,
          status: 'OUVERT',
          fields: withSampleFields({}, props.type.fieldDefinitions).dossierFields,
        },
        variables: {},
      },
    })
  })
}

function create() {
  return run(async () => {
    await load()
    const templateKey = existing.value || firstFree(slugFrom(label.value) || 'notification', templates.value.map((tpl) => tpl.templateKey), '-')
    await createNotificationTemplate({
      templateKey,
      label: label.value.trim(),
      locale: locale.value.trim() || undefined,
      variantKey: variant.value.trim() || undefined,
      subject: subject.value,
      textBody: textBody.value,
      htmlBody: htmlBody.value || null,
    })
    const created = [templateKey, locale.value.trim(), variant.value.trim()] as const
    notice.value = t('admin.setup.notifications.created', { label: label.value.trim() })
    existing.value = ''
    label.value = ''
    variant.value = ''
    subject.value = ''
    textBody.value = ''
    htmlBody.value = ''
    preview.value = null
    await load()
    emit('created', ...created)
  })
}

onMounted(() => run(load))
// La saisie est conservée d'un onglet à l'autre : au retour, seule la liste est relue.
let firstActivation = true
onActivated(() => {
  if (!firstActivation) load().catch(() => {})
  firstActivation = false
})
</script>

<template>
  <div data-testid="setup-notifications">
    <p>
      {{ t('admin.setup.notifications.help') }}
      <RouterLink to="/admin/notification-templates">{{ t('admin.setup.notifications.all') }}</RouterLink>
    </p>
    <p v-if="error" class="error" role="alert" data-testid="setup-error">{{ error }}</p>
    <p v-if="notice" role="status">{{ notice }}</p>
    <ul v-if="templates.length">
      <li v-for="tpl in templates" :key="tpl.id">
        {{ tpl.label || tpl.templateKey }} ({{ tpl.templateKey }}, v{{ tpl.version }}, {{ tpl.locale ?? '—' }}, {{ tpl.status }})
      </li>
    </ul>
    <form @submit.prevent="create">
      <label>{{ t('admin.setup.templates.existing') }}
        <select v-model="existing" data-testid="setup-notification-existing">
          <option value="">{{ t('admin.setup.templates.new') }}</option>
          <option v-for="[key, name] in known" :key="key" :value="key">{{ name }} ({{ key }})</option>
        </select>
      </label>
      <label>{{ t('admin.setup.templates.label') }} <input v-model="label" required data-testid="setup-notification-label" /></label>
      <label>{{ t('admin.setup.templates.locale') }} <input v-model="locale" maxlength="20" data-testid="setup-notification-locale" /></label>
      <label>{{ t('admin.setup.templates.variant') }} <input v-model="variant" maxlength="100" data-testid="setup-notification-variant" /></label>
      <label>{{ t('admin.notificationTemplates.fields.subject') }}
        <input ref="subjectInput" v-model="subject" required data-testid="setup-notification-subject" />
      </label>
      <VariableInsert v-model="subject" exact :groups="groups" :target="() => subjectInput" testid="setup-insert-subject"
        :label="t('admin.notificationTemplates.insert.intoSubject')" />
      <label>{{ t('admin.notificationTemplates.fields.textBody') }}
        <textarea ref="textInput" v-model="textBody" rows="5" required data-testid="setup-notification-text" />
      </label>
      <VariableInsert v-model="textBody" exact :groups="groups" :target="() => textInput" testid="setup-insert-text"
        :label="t('admin.notificationTemplates.insert.intoTextBody')" />
      <label>{{ t('admin.notificationTemplates.fields.htmlBody') }}
        <textarea ref="htmlInput" v-model="htmlBody" rows="4" />
      </label>
      <VariableInsert v-model="htmlBody" exact :groups="groups" :target="() => htmlInput" testid="setup-insert-html"
        :label="t('admin.notificationTemplates.insert.intoHtmlBody')" />
      <button type="button" :disabled="busy" data-testid="setup-notification-preview" @click="showPreview">
        {{ t('admin.notificationTemplates.preview') }}
      </button>
      <button type="submit" :disabled="busy" data-testid="setup-notification-create">{{ t('admin.setup.notifications.create') }}</button>
    </form>
    <div v-if="preview" data-testid="setup-notification-rendered">
      <p><strong>{{ preview.subject }}</strong></p>
      <pre>{{ preview.textBody }}</pre>
      <iframe v-if="preview.htmlBody" class="rendered" sandbox="" :title="t('admin.notificationTemplates.htmlTitle')" :srcdoc="preview.htmlBody" />
    </div>
  </div>
</template>

<style scoped>
pre { white-space: pre-wrap; }
.rendered { width: 100%; min-height: 10rem; border: 1px solid #ddd; background: #fff; }
</style>

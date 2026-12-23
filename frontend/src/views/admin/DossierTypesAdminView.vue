<script setup lang="ts">
import DeadlinePanel from '@/components/admin/DeadlinePanel.vue'
import ReplyWorkflowPanel from '@/components/admin/ReplyWorkflowPanel.vue'
import { useI18n } from 'vue-i18n'
import { ref, watch } from 'vue'
import {
  createDossierType,
  listDossierTypes,
  listAllDossierTypes,
  updateDossierType,
  grantDossierTypeAcl,
  revokeDossierTypeAcl,
} from '@/api/dossierTypes'
import { getRetentionSettings, upsertRetentionSettings } from '@/api/retentionSettings'
import TenantCalendarPanel from '@/components/admin/TenantCalendarPanel.vue'
import { getSlaSettings, upsertSlaSettings } from '@/api/slaSettings'
import { listNotificationWebhooks, type NotificationWebhook } from '@/api/notificationWebhooks'
import DossierTypeGroupAccess from './DossierTypeGroupAccess.vue'
import type { DossierPermission, DossierType, FieldDefinition, PieceType, SchemaDuplicate } from '@/api/types'
import { schemaDuplicatesOf, toProblemDetail } from '@/api/http'
import ReferenceSelect from '@/components/common/ReferenceSelect.vue'
import { listAllWorkflowTypeConfigs } from '@/api/workflows'
import { listUserDirectory } from '@/api/userGroups'
import AdminPager from '@/components/admin/AdminPager.vue'
import FormDesigner from '@/components/dossier/FormDesigner.vue'
import DocumentTemplateKeysEditor from '@/components/dossier/DocumentTemplateKeysEditor.vue'
import PieceTypesEditor from '@/components/dossier/PieceTypesEditor.vue'
import { validateFieldDefinitions } from '@/dossier/validateFieldDefinitions'
import { validatePieceTypes } from '@/dossier/validatePieceTypes'
import { useAdminListQuery } from '@/composables/useAdminListQuery'

const { page, size } = useAdminListQuery()
const types = ref<DossierType[]>([])
const totalPages = ref(0)
const error = ref<string | null>(null)
const retentionDaysDefault = ref<number | null>(null)
const retentionConfigured = ref(false)
const retentionDraft = ref(365)
const slaTargetPercent = ref(95)
const slaConfigured = ref(false)
const alertingEnabled = ref(false)
const alertIntervalMinutes = ref(60)
const alertEmailsText = ref('')
const alertWebhookIds = ref<string[]>([])
const biExportEnabled = ref(false)
const biIntervalHours = ref(24)
const biRetentionDays = ref(30)
const enabledWebhooks = ref<NotificationWebhook[]>([])
const form = ref({
  code: '',
  label: '',
  workflowKey: '',
  active: true,
  retentionMode: 'inherit' as 'inherit' | 'days' | 'never',
  retentionDays: 365,
  slaTargetHours: null as number | null,
  allowUnknownFields: false,
  fieldDefinitions: [] as FieldDefinition[],
  documentTemplateKeys: [] as string[],
  pieceTypes: [] as PieceType[],
})
const acl = ref({ code: '', subjectUserId: '', permission: 'VIEW' as DossierPermission })

const editingCode = ref<string | null>(null)
const editDraft = ref<{
  allowUnknownFields: boolean
  fieldDefinitions: FieldDefinition[]
  documentTemplateKeys: string[]
  pieceTypes: PieceType[]
}>({
  allowUnknownFields: false,
  fieldDefinitions: [],
  documentTemplateKeys: [],
  pieceTypes: [],
})
const editFieldErrors = ref<string[]>([])
/** Refus 409 : détail et doublons affichés tels quels, sans redécouper la valeur. */
const schemaNotice = ref<SchemaNotice | null>(null)
const editSchemaNotice = ref<SchemaNotice | null>(null)

interface SchemaNotice {
  detail: string
  duplicates: SchemaDuplicate[]
}

const SCHEMA_REFERENCE_LIMIT = 20

function schemaNoticeOf(err: unknown, fallback: string): SchemaNotice {
  const problem = toProblemDetail(err)
  return { detail: problem.detail ?? fallback, duplicates: schemaDuplicatesOf(problem) }
}

function duplicateReferences(duplicate: SchemaDuplicate): string {
  const total = duplicate.referenceCount ?? duplicate.references.length
  const shown = duplicate.references.slice(0, SCHEMA_REFERENCE_LIMIT)
  const list = shown.join(', ')
  return total > shown.length ? t('admin.types.duplicateReferences', { references: list, total }) : list
}

function retentionLabel(type: DossierType): string {
  if (type.retentionNever) return t('admin.types.retentionLabel.never')
  if (type.retentionDays != null) return t('admin.types.retentionLabel.days', { n: type.retentionDays })
  return t('admin.types.retentionLabel.inherit')
}

type Options = { value: string; label: string }[] | null
const workflowOptions = ref<Options>(null)
const typeOptions = ref<Options>(null)
const userOptions = ref<Options>(null)

/** Listes d'aide à la saisie : un échec laisse le champ en saisie libre. */
async function optionsOf<T>(load: () => Promise<T[]>, toOption: (item: T) => { value: string; label: string }): Promise<Options> {
  try {
    return (await load()).map(toOption)
  } catch {
    return null
  }
}

async function loadReferences() {
  ;[workflowOptions.value, typeOptions.value, userOptions.value] = await Promise.all([
    optionsOf(listAllWorkflowTypeConfigs, (c) => ({ value: c.workflowKey, label: `${c.label} (${c.workflowKey})` })),
    optionsOf(listAllDossierTypes, (d) => ({ value: d.code, label: `${d.label} (${d.code})` })),
    optionsOf(listUserDirectory, (u) => ({ value: u.userId, label: `${u.displayName} (${u.userId})` })),
  ])
}

async function refresh() {
  void loadReferences()
  const result = await listDossierTypes({ page: page.value, size: size.value })
  types.value = result.content
  totalPages.value = result.totalPages
  try {
    const settings = await getRetentionSettings()
    retentionConfigured.value = true
    retentionDaysDefault.value = settings.defaultRetentionDays
    retentionDraft.value = settings.defaultRetentionDays
  } catch (err) {
    const status = toProblemDetail(err).status
    if (status === 404) {
      retentionConfigured.value = false
      retentionDaysDefault.value = null
    } else {
      throw err
    }
  }
  try {
    const sla = await getSlaSettings()
    slaConfigured.value = true
    slaTargetPercent.value = sla.complianceTargetPercent
    alertingEnabled.value = sla.alertingEnabled
    alertIntervalMinutes.value = sla.alertIntervalMinutes
    alertEmailsText.value = sla.alertEmails.join('\n')
    alertWebhookIds.value = [...sla.webhookIds]
    biExportEnabled.value = sla.biExportEnabled
    biIntervalHours.value = sla.biIntervalHours
    biRetentionDays.value = sla.biRetentionDays
  } catch (err) {
    const status = toProblemDetail(err).status
    if (status === 404) {
      slaConfigured.value = false
    } else {
      throw err
    }
  }
  try {
    const hooks = await listNotificationWebhooks({ page: 0, size: 100 })
    enabledWebhooks.value = hooks.content.filter((hook) => hook.enabled)
  } catch {
    enabledWebhooks.value = []
  }
}

watch(
  [page, size],
  () => {
    void refresh().catch((err) => {
      error.value = toProblemDetail(err).detail ?? t('admin.types.errors.load')
    })
  },
  { immediate: true },
)

async function saveRetention() {
  error.value = null
  try {
    const saved = await upsertRetentionSettings(retentionDraft.value)
    retentionConfigured.value = true
    retentionDaysDefault.value = saved.defaultRetentionDays
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.types.errors.retention')
  }
}

async function saveSla() {
  error.value = null
  try {
    const saved = await upsertSlaSettings({
      complianceTargetPercent: slaTargetPercent.value,
      alertingEnabled: alertingEnabled.value,
      alertIntervalMinutes: alertIntervalMinutes.value,
      alertEmails: alertEmailsText.value
        .split(/[\n,]/)
        .map((email) => email.trim())
        .filter((email) => email.length > 0),
      webhookIds: alertWebhookIds.value,
      biExportEnabled: biExportEnabled.value,
      biIntervalHours: biIntervalHours.value,
      biRetentionDays: biRetentionDays.value,
    })
    slaConfigured.value = true
    slaTargetPercent.value = saved.complianceTargetPercent
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.types.errors.sla')
  }
}

/** TODO §106 — erreurs de saisie des types de pièces, traduites. */
function pieceTypeMessages(pieceTypes: PieceType[]): string[] {
  return validatePieceTypes(pieceTypes).map((issue) =>
    issue.code === 'tooMany'
      ? t('dossier.pieceTypes.errors.tooMany')
      : t(`dossier.pieceTypes.errors.${issue.code}`, { key: issue.key }),
  )
}

function retentionPayload() {
  if (form.value.retentionMode === 'never') {
    return { retentionDays: null, retentionNever: true }
  }
  if (form.value.retentionMode === 'days') {
    return { retentionDays: form.value.retentionDays, retentionNever: false }
  }
  return { retentionDays: null, retentionNever: false }
}

async function create() {
  error.value = null
  schemaNotice.value = null
  const fieldErrors = [
    ...validateFieldDefinitions(form.value.fieldDefinitions),
    ...pieceTypeMessages(form.value.pieceTypes),
  ]
  if (fieldErrors.length > 0) {
    error.value = fieldErrors.join(' ')
    return
  }
  try {
    await createDossierType({
      code: form.value.code,
      label: form.value.label,
      workflowKey: form.value.workflowKey,
      active: form.value.active,
      allowUnknownFields: form.value.allowUnknownFields,
      fieldDefinitions: form.value.fieldDefinitions,
      slaTargetHours: form.value.slaTargetHours || null,
      documentTemplateKeys: form.value.documentTemplateKeys,
      pieceTypes: form.value.pieceTypes,
      ...retentionPayload(),
    })
    form.value = {
      code: '',
      label: '',
      workflowKey: '',
      active: true,
      retentionMode: 'inherit',
      retentionDays: 365,
      slaTargetHours: null,
      allowUnknownFields: false,
      fieldDefinitions: [],
      documentTemplateKeys: [],
      pieceTypes: [],
    }
    await refresh()
  } catch (err) {
    schemaNotice.value = schemaNoticeOf(err, t('admin.types.errors.create'))
  }
}

function startEditFields(type: DossierType) {
  editingCode.value = type.code
  editDraft.value = {
    allowUnknownFields: type.allowUnknownFields,
    fieldDefinitions: [...type.fieldDefinitions],
    documentTemplateKeys: [...(type.documentTemplateKeys ?? [])],
    pieceTypes: (type.pieceTypes ?? []).map((pieceType) => ({ ...pieceType })),
  }
  editFieldErrors.value = []
  editSchemaNotice.value = null
}

function cancelEditFields() {
  editingCode.value = null
  editFieldErrors.value = []
  editSchemaNotice.value = null
}

async function saveEditFields() {
  const fieldErrors = [
    ...validateFieldDefinitions(editDraft.value.fieldDefinitions),
    ...pieceTypeMessages(editDraft.value.pieceTypes),
  ]
  if (fieldErrors.length > 0) {
    editFieldErrors.value = fieldErrors
    editSchemaNotice.value = null
    return
  }
  try {
    await updateDossierType(editingCode.value as string, {
      allowUnknownFields: editDraft.value.allowUnknownFields,
      fieldDefinitions: editDraft.value.fieldDefinitions,
      documentTemplateKeys: editDraft.value.documentTemplateKeys,
      pieceTypes: editDraft.value.pieceTypes,
    })
    editingCode.value = null
    editFieldErrors.value = []
    editSchemaNotice.value = null
    await refresh()
  } catch (err) {
    editFieldErrors.value = []
    editSchemaNotice.value = schemaNoticeOf(err, t('admin.types.errors.schema'))
  }
}

async function toggleActive(type: DossierType) {
  await updateDossierType(type.code, { active: !type.active })
  await refresh()
}

async function setTypeNever(type: DossierType) {
  await updateDossierType(type.code, { retentionNever: true, retentionDays: null })
  await refresh()
}

async function setTypeInherit(type: DossierType) {
  await updateDossierType(type.code, { retentionNever: false, retentionDays: null })
  await refresh()
}

async function clearTypeSla(type: DossierType) {
  error.value = null
  try {
    await updateDossierType(type.code, { clearSlaTargetHours: true })
    await refresh()
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.types.errors.clearSla')
  }
}

async function grant() {
  await grantDossierTypeAcl(acl.value.code, acl.value.subjectUserId, acl.value.permission)
  acl.value.subjectUserId = ''
}

async function revoke() {
  await revokeDossierTypeAcl(acl.value.code, acl.value.subjectUserId)
  acl.value.subjectUserId = ''
}

const { t } = useI18n()
</script>

<template>
  <section>
    <h1>{{ t('admin.types.title') }}</h1>
    <p v-if="error" class="error">{{ error }}</p>
    <div v-if="schemaNotice" class="error schema-notice" role="alert">
      <p data-testid="schema-detail">{{ schemaNotice.detail }}</p>
      <ul v-if="schemaNotice.duplicates.length">
        <li v-for="(duplicate, index) in schemaNotice.duplicates" :key="index" data-testid="schema-duplicate">
          {{ t('admin.types.duplicate', { field: duplicate.field, value: duplicate.value, references: duplicateReferences(duplicate) }) }}
        </li>
      </ul>
    </div>

    <section class="retention-block" aria-labelledby="retention-heading">
      <h2 id="retention-heading">{{ t('admin.types.retention') }}</h2>
      <p v-if="!retentionConfigured" class="hint">
        {{ t('admin.types.noRetention') }}
      </p>
      <p v-else class="hint">{{ t('admin.types.currentRetention', { days: retentionDaysDefault }) }}</p>
      <form class="admin-form" @submit.prevent="saveRetention">
        <label>
          {{ t('admin.types.defaultDays') }}
          <input
            v-model.number="retentionDraft"
            type="number"
            min="1"
            required
            data-testid="retention-default-days"
          />
        </label>
        <button type="submit" data-testid="retention-save">{{ t('admin.types.saveRetention') }}</button>
      </form>
    </section>

    <TenantCalendarPanel />

    <section class="retention-block" aria-labelledby="sla-heading">
      <h2 id="sla-heading">{{ t('admin.types.slaTitle') }}</h2>
      <p v-if="!slaConfigured" class="hint">{{ t('admin.types.noSla') }}</p>
      <form class="admin-form" data-testid="sla-settings-form" @submit.prevent="saveSla">
        <label>
          {{ t('admin.types.slaTarget') }}
          <input
            v-model.number="slaTargetPercent"
            type="number"
            min="1"
            max="100"
            required
            data-testid="sla-target-percent"
          />
        </label>
        <label>
          <input v-model="alertingEnabled" type="checkbox" data-testid="sla-alerting-enabled" />
          {{ t('admin.types.slaAlerting') }}
        </label>
        <label>
          {{ t('admin.types.alertInterval') }}
          <input
            v-model.number="alertIntervalMinutes"
            type="number"
            min="15"
            max="10080"
            required
            data-testid="sla-alert-interval"
          />
        </label>
        <label>
          {{ t('admin.types.alertEmails') }}
          <textarea v-model="alertEmailsText" rows="3" data-testid="sla-alert-emails" />
        </label>
        <label>
          {{ t('admin.types.alertWebhooks') }}
          <select
            v-model="alertWebhookIds"
            multiple
            data-testid="sla-alert-webhooks"
          >
            <option v-for="hook in enabledWebhooks" :key="hook.id" :value="hook.id">
              {{ hook.name }}
            </option>
          </select>
        </label>
        <label>
          <input v-model="biExportEnabled" type="checkbox" data-testid="sla-bi-enabled" />
          {{ t('admin.types.biExport') }}
        </label>
        <label>
          {{ t('admin.types.biInterval') }}
          <input
            v-model.number="biIntervalHours"
            type="number"
            min="1"
            max="720"
            required
            data-testid="sla-bi-interval"
          />
        </label>
        <label>
          {{ t('admin.types.biRetention') }}
          <input
            v-model.number="biRetentionDays"
            type="number"
            min="1"
            max="365"
            required
            data-testid="sla-bi-retention"
          />
        </label>
        <button type="submit" data-testid="sla-save">{{ t('admin.types.saveSla') }}</button>
      </form>
    </section>

    <form class="admin-form" data-testid="type-create-form" @submit.prevent="create">
      <input v-model="form.code" :placeholder="t('admin.types.codePlaceholder')" required />
      <input v-model="form.label" :placeholder="t('admin.types.labelPlaceholder')" required />
      <ReferenceSelect
        v-model="form.workflowKey"
        :options="workflowOptions"
        :placeholder="t('admin.types.workflowKeyPlaceholder')"
        testid="type-workflow-key"
        allow-custom
        required
      />
      <select v-model="form.retentionMode" data-testid="type-retention-mode">
        <option value="inherit">{{ t('admin.types.retentionInherit') }}</option>
        <option value="days">{{ t('admin.types.retentionDays') }}</option>
        <option value="never">{{ t('admin.types.retentionNever') }}</option>
      </select>
      <input
        v-if="form.retentionMode === 'days'"
        v-model.number="form.retentionDays"
        type="number"
        min="1"
        :placeholder="t('admin.types.daysPlaceholder')"
        data-testid="type-retention-days"
        required
      />
      <input
        v-model.number="form.slaTargetHours"
        type="number"
        min="1"
        :placeholder="t('admin.types.slaHoursPlaceholder')"
        data-testid="type-sla-hours"
      />
      <label class="allow-unknown-fields">
        <input v-model="form.allowUnknownFields" type="checkbox" data-testid="type-allow-unknown-fields" />
        {{ t('admin.types.allowUnknown') }}
      </label>
      <FormDesigner v-model="form.fieldDefinitions" />
      <fieldset>
        <legend>{{ t('admin.types.allowedTemplates') }}</legend>
        <DocumentTemplateKeysEditor v-model="form.documentTemplateKeys" />
      </fieldset>
      <fieldset>
        <legend>{{ t('dossier.pieceTypes.legend') }}</legend>
        <PieceTypesEditor v-model="form.pieceTypes" />
      </fieldset>
      <button type="submit">{{ t('admin.types.create') }}</button>
    </form>
    <table>
      <thead>
        <tr>
          <th>{{ t('admin.types.code') }}</th>
          <th>{{ t('admin.types.label') }}</th>
          <th>{{ t('admin.types.workflow') }}</th>
          <th>{{ t('admin.types.active') }}</th>
          <th>{{ t('admin.types.retentionHeader') }}</th>
          <th />
        </tr>
      </thead>
      <tbody>
        <tr v-for="type in types" :key="type.code">
          <td>{{ type.code }}</td>
          <td>{{ type.label }}</td>
          <td>{{ type.workflowKey }}</td>
          <td>{{ type.active ? t('admin.types.yes') : t('admin.types.no') }}</td>
          <td data-testid="type-retention-label">{{ retentionLabel(type) }}</td>
          <td class="actions">
            <button type="button" @click="toggleActive(type)">{{ t('admin.types.toggle') }}</button>
            <button type="button" @click="setTypeNever(type)">{{ t('admin.types.never') }}</button>
            <button type="button" @click="setTypeInherit(type)">{{ t('admin.types.inherit') }}</button>
            <button
              v-if="type.slaTargetHours != null"
              type="button"
              data-testid="type-clear-sla"
              @click="clearTypeSla(type)"
            >
              {{ t('admin.types.clearSla') }}
            </button>
            <RouterLink
              :to="`/admin/dossier-types/${encodeURIComponent(type.code)}/readiness`"
              data-testid="type-readiness"
            >
              {{ t('admin.types.readiness') }}
            </RouterLink>
            <button type="button" data-testid="type-edit-fields" @click="startEditFields(type)">
              {{ t('admin.types.editFields') }}
            </button>
          </td>
        </tr>
      </tbody>
    </table>
    <AdminPager v-model="page" :total-pages="totalPages" />

    <section v-if="editingCode" class="edit-fields-panel" data-testid="type-edit-fields-panel">
      <h2>{{ t('admin.types.editFieldsTitle', { code: editingCode }) }}</h2>
      <p v-if="editFieldErrors.length" class="error">{{ editFieldErrors.join(' ') }}</p>
      <div v-if="editSchemaNotice" class="error schema-notice" role="alert">
        <p data-testid="schema-detail">{{ editSchemaNotice.detail }}</p>
        <ul v-if="editSchemaNotice.duplicates.length">
          <li v-for="(duplicate, index) in editSchemaNotice.duplicates" :key="index" data-testid="schema-duplicate">
            {{ t('admin.types.duplicate', { field: duplicate.field, value: duplicate.value, references: duplicateReferences(duplicate) }) }}
          </li>
        </ul>
      </div>
      <label class="allow-unknown-fields">
        <input v-model="editDraft.allowUnknownFields" type="checkbox" data-testid="type-allow-unknown-fields" />
        {{ t('admin.types.allowUnknown') }}
      </label>
      <FormDesigner v-model="editDraft.fieldDefinitions" />
      <fieldset>
        <legend>{{ t('admin.types.allowedTemplates') }}</legend>
        <DocumentTemplateKeysEditor v-model="editDraft.documentTemplateKeys" />
      </fieldset>
      <fieldset>
        <legend>{{ t('dossier.pieceTypes.legend') }}</legend>
        <PieceTypesEditor v-model="editDraft.pieceTypes" />
      </fieldset>
      <DeadlinePanel
        :type-code="editingCode"
        :date-fields="editDraft.fieldDefinitions.filter((field) => field.type === 'DATE').map((field) => field.name)"
      />
      <ReplyWorkflowPanel
        :type-code="editingCode"
        :child-type-codes="types.map((type) => type.code).filter((code) => code !== editingCode)"
      />
      <div class="edit-fields-panel__actions">
        <button type="button" data-testid="type-edit-fields-save" @click="saveEditFields">{{ t('admin.types.save') }}</button>
        <button type="button" data-testid="type-edit-fields-cancel" @click="cancelEditFields">{{ t('common.cancel') }}</button>
      </div>
    </section>

    <h2>{{ t('admin.types.aclTitle') }}</h2>
    <form class="admin-form" data-testid="acl-form" @submit.prevent="grant">
      <ReferenceSelect v-model="acl.code" :options="typeOptions" :placeholder="t('admin.types.aclCode')" testid="acl-code" required />
      <ReferenceSelect
        v-model="acl.subjectUserId"
        :options="userOptions"
        :placeholder="t('admin.types.aclUser')"
        testid="acl-user"
        allow-custom
        required
      />
      <select v-model="acl.permission">
        <option value="VIEW">VIEW</option>
        <option value="EDIT">EDIT</option>
      </select>
      <button type="submit">{{ t('admin.types.grant') }}</button>
      <button type="button" @click="revoke">{{ t('admin.types.revoke') }}</button>
    </form>
    <DossierTypeGroupAccess :types="types" />
  </section>
</template>

<style scoped>
.admin-form {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
  margin: 1rem 0;
  align-items: end;
}
.retention-block {
  margin: 1rem 0 1.5rem;
  padding-bottom: 1rem;
  border-bottom: 1px solid #ddd;
}
.hint {
  color: #555;
  font-size: 0.95rem;
}
table {
  width: 100%;
  border-collapse: collapse;
}
th,
td {
  border-bottom: 1px solid #ddd;
  text-align: left;
  padding: 0.45rem;
}
.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 0.35rem;
}
.error {
  color: #c92a2a;
}
.allow-unknown-fields {
  flex-direction: row !important;
  align-items: center;
  gap: 0.4rem !important;
}
.edit-fields-panel {
  margin-top: 1.5rem;
  padding-top: 1rem;
  border-top: 1px solid #ddd;
}
.schema-notice li {
  white-space: pre-wrap;
}
.edit-fields-panel__actions {
  display: flex;
  gap: 0.5rem;
  margin-top: 0.5rem;
}
button,
input,
select {
  padding: 0.4rem 0.6rem;
}
label {
  display: flex;
  flex-direction: column;
  gap: 0.25rem;
  font-size: 0.9rem;
}
</style>

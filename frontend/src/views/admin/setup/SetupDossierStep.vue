<script setup lang="ts">
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { createDossierType, updateDossierType } from '@/api/dossierTypes'
import { toProblemDetail } from '@/api/http'
import type { DossierType, FieldDefinition, PieceType } from '@/api/types'
import FormDesigner from '@/components/dossier/FormDesigner.vue'
import PieceTypesEditor from '@/components/dossier/PieceTypesEditor.vue'
import { validateFieldDefinitions } from '@/dossier/validateFieldDefinitions'
import { validatePieceTypes } from '@/dossier/validatePieceTypes'
import { codeFrom } from './keys'
import { freeProcessKey } from './processKey'

/** §186 — étape 1 : le dossier. Le type est créé inactif et le reste jusqu'à la mise en service. */
const props = defineProps<{ type: DossierType | null }>()
const emit = defineEmits<{ saved: [DossierType] }>()
const { t } = useI18n()

const label = ref(props.type?.label ?? '')
const code = ref(props.type?.code ?? '')
const codeTouched = ref(false)
const fields = ref<FieldDefinition[]>([...(props.type?.fieldDefinitions ?? [])])
const pieces = ref<PieceType[]>((props.type?.pieceTypes ?? []).map((p) => ({ ...p })))
const error = ref<string | null>(null)
const busy = ref(false)

watch(label, (value) => {
  if (!props.type && !codeTouched.value) code.value = codeFrom(value)
})

function problems(): string[] {
  return [
    ...validateFieldDefinitions(fields.value),
    ...validatePieceTypes(pieces.value).map((issue) =>
      issue.code === 'tooMany' ? t('dossier.pieceTypes.errors.tooMany') : t(`dossier.pieceTypes.errors.${issue.code}`, { key: issue.key })),
  ]
}

async function save() {
  const found = problems()
  if (found.length) {
    error.value = found.join(' ')
    return
  }
  error.value = null
  busy.value = true
  try {
    const common = { label: label.value.trim(), fieldDefinitions: fields.value, pieceTypes: pieces.value }
    const saved = props.type
      ? await updateDossierType(props.type.code, common)
      : await createDossierType({
          ...common,
          code: code.value.trim(),
          workflowKey: await freeProcessKey(code.value.trim()),
          active: false,
          allowUnknownFields: false,
        })
    emit('saved', saved)
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.setup.dossier.error')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <form data-testid="setup-dossier" @submit.prevent="save">
    <p>{{ t('admin.setup.dossier.help') }}</p>
    <p v-if="error" class="error" role="alert" data-testid="setup-error">{{ error }}</p>
    <label>{{ t('admin.setup.dossier.label') }}
      <input v-model="label" required maxlength="200" data-testid="setup-label" />
    </label>
    <label>{{ t('admin.setup.dossier.code') }}
      <input v-model="code" required pattern="[A-Za-z0-9_\-]{1,64}" :disabled="!!type" data-testid="setup-code" @input="codeTouched = true" />
    </label>
    <h3>{{ t('admin.setup.dossier.fields') }}</h3>
    <FormDesigner v-model="fields" />
    <h3>{{ t('admin.setup.dossier.pieces') }}</h3>
    <PieceTypesEditor v-model="pieces" />
    <button type="submit" :disabled="busy" data-testid="setup-next">{{ t('admin.setup.saveAndContinue') }}</button>
  </form>
</template>

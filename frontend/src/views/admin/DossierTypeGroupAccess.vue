<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import {
  grantDossierTypeGroupAccess,
  listDossierTypeGroupAccess,
  revokeDossierTypeGroupAccess,
  type DossierTypeGroupAccess,
} from '@/api/dossierTypes'
import { listUserGroupOptions, type UserGroupOption } from '@/api/userGroups'
import { toProblemDetail } from '@/api/http'
import type { DossierPermission } from '@/api/types'

defineProps<{ types: { code: string; label: string }[] }>()

const { t } = useI18n()
const groups = ref<UserGroupOption[]>([])
const access = ref<DossierTypeGroupAccess[]>([])
const typeCode = ref('')
const groupCode = ref('')
const permission = ref<DossierPermission>('VIEW')
const error = ref<string | null>(null)

async function run(operation: () => Promise<void>) {
  error.value = null
  try {
    await operation()
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.types.groupAccess.error')
  }
}

async function load() {
  const code = typeCode.value
  const result = code ? await listDossierTypeGroupAccess(code) : []
  // Un autre type a pu être choisi pendant le chargement.
  if (code === typeCode.value) access.value = result
}

function groupLabel(code: string): string {
  return groups.value.find((group) => group.code === code)?.label ?? code
}

function grant() {
  return run(async () => {
    await grantDossierTypeGroupAccess(typeCode.value, groupCode.value, permission.value)
    await load()
  })
}

function revoke(code: string) {
  return run(async () => {
    await revokeDossierTypeGroupAccess(typeCode.value, code)
    await load()
  })
}

watch(typeCode, () => {
  access.value = []
  void run(load)
})

onMounted(() =>
  run(async () => {
    groups.value = (await listUserGroupOptions()) ?? []
  }),
)
</script>

<template>
  <section class="group-access">
    <h3>{{ t('admin.types.groupAccess.title') }}</h3>
    <p>{{ t('admin.types.groupAccess.help') }}</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <form class="group-access__form" @submit.prevent="grant">
      <label>
        {{ t('admin.types.groupAccess.type') }}
        <select v-model="typeCode" data-testid="group-acl-type" required>
          <option value="">{{ t('admin.types.groupAccess.choose') }}</option>
          <option v-for="type in types" :key="type.code" :value="type.code">{{ type.label }} ({{ type.code }})</option>
        </select>
      </label>
      <label>
        {{ t('admin.types.groupAccess.group') }}
        <select v-model="groupCode" data-testid="group-acl-group" required>
          <option value="">{{ t('admin.types.groupAccess.choose') }}</option>
          <option v-for="group in groups" :key="group.code" :value="group.code">{{ group.label }} ({{ group.code }})</option>
        </select>
      </label>
      <label>
        {{ t('admin.types.groupAccess.permission') }}
        <select v-model="permission" data-testid="group-acl-permission">
          <option value="VIEW">VIEW</option>
          <option value="EDIT">EDIT</option>
        </select>
      </label>
      <button type="submit">{{ t('admin.types.groupAccess.grant') }}</button>
    </form>
    <template v-if="typeCode">
      <ul v-if="access.length" data-testid="group-acl-list">
        <li v-for="entry in access" :key="entry.groupCode">
          {{ groupLabel(entry.groupCode) }} ({{ entry.groupCode }}) : {{ entry.permission }}
          <button type="button" data-testid="group-acl-remove" @click="revoke(entry.groupCode)">
            {{ t('admin.types.groupAccess.remove') }}
          </button>
        </li>
      </ul>
      <p v-else>{{ t('admin.types.groupAccess.empty') }}</p>
    </template>
  </section>
</template>

<style scoped>
.group-access__form {
  display: flex;
  flex-wrap: wrap;
  gap: 0.5rem;
  align-items: end;
}
</style>

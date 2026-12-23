<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { grantDossierTypeGroupAccess, listDossierTypeGroupAccess, revokeDossierTypeGroupAccess, type DossierTypeGroupAccess } from '@/api/dossierTypes'
import { addUserGroupMember, createUserGroup, listUserDirectory, listUserGroups, type DirectoryUser, type UserGroup } from '@/api/userGroups'
import { toProblemDetail } from '@/api/http'
import type { DossierPermission, DossierType } from '@/api/types'
import { codeFrom, firstFree } from './keys'

/** §186 — étape 2 : les groupes qui traitent (EDIT) et qui consultent (VIEW), créés et peuplés sur place. */
const props = defineProps<{ type: DossierType }>()
const emit = defineEmits<{ next: [] }>()
const { t } = useI18n()

const groups = ref<UserGroup[]>([])
const users = ref<DirectoryUser[]>([])
const access = ref<DossierTypeGroupAccess[]>([])
const existing = ref('')
const newLabel = ref('')
const newIdpGroup = ref('')
const permission = ref<DossierPermission>('EDIT')
const picked = ref<Record<string, string>>({})
const error = ref<string | null>(null)
const busy = ref(false)

const rows = computed(() => access.value.map((entry) => ({ ...entry, group: groups.value.find((g) => g.code === entry.groupCode) })))
const unused = computed(() => groups.value.filter((g) => !access.value.some((a) => a.groupCode === g.code)))
const canContinue = computed(() => access.value.some((a) => a.permission === 'EDIT'))

function names(group: UserGroup): string {
  return group.members.map((member) => member.displayName).join(', ')
}

async function load() {
  groups.value = await listUserGroups()
  access.value = await listDossierTypeGroupAccess(props.type.code)
}

async function run(operation: () => Promise<void>) {
  error.value = null
  busy.value = true
  try {
    await operation()
  } catch (err) {
    error.value = toProblemDetail(err).detail ?? t('admin.setup.actors.error')
  } finally {
    busy.value = false
  }
}

function addExisting() {
  return run(async () => {
    await grantDossierTypeGroupAccess(props.type.code, existing.value, permission.value)
    existing.value = ''
    await load()
  })
}

function createGroup() {
  return run(async () => {
    const code = firstFree(codeFrom(newLabel.value) || 'GROUPE', groups.value.map((g) => g.code), '_')
    await createUserGroup({ code, label: newLabel.value.trim(), idpGroup: newIdpGroup.value.trim() || null })
    newLabel.value = ''
    newIdpGroup.value = ''
    // Le groupe existe même si l'accès échoue : on le relit avant.
    groups.value = await listUserGroups()
    await grantDossierTypeGroupAccess(props.type.code, code, permission.value)
    await load()
  })
}

function addMember(code: string) {
  const userId = picked.value[code]
  if (!userId) return
  return run(async () => {
    await addUserGroupMember(code, userId)
    picked.value[code] = ''
    await load()
  })
}

function revoke(code: string) {
  return run(async () => {
    await revokeDossierTypeGroupAccess(props.type.code, code)
    await load()
  })
}

watch(canContinue, () => (error.value = null))

onMounted(() =>
  run(async () => {
    await load()
    users.value = await listUserDirectory()
  }),
)
</script>

<template>
  <div data-testid="setup-actors">
    <p>{{ t('admin.setup.actors.help') }}</p>
    <p v-if="error" class="error" role="alert" data-testid="setup-error">{{ error }}</p>

    <ul v-if="rows.length">
      <li v-for="row in rows" :key="row.groupCode" data-testid="setup-actor">
        <strong>{{ row.group?.label ?? row.groupCode }}</strong>
        — {{ t(`admin.setup.actors.permissions.${row.permission}`) }}
        <button type="button" :disabled="busy" data-testid="setup-actor-remove" @click="revoke(row.groupCode)">
          {{ t('admin.setup.actors.remove') }}
        </button>
        <div>
          <span v-if="row.group?.members.length">{{ names(row.group) }}</span>
          <span v-else-if="row.group?.idpGroup">{{ t('admin.setup.actors.idpMembers', { group: row.group.idpGroup }) }}</span>
          <span v-else class="warn" data-testid="setup-actor-empty">{{ t('admin.setup.actors.empty') }}</span>
        </div>
        <label>{{ t('admin.setup.actors.member') }}
          <select v-model="picked[row.groupCode]" data-testid="setup-member">
            <option value="">—</option>
            <option v-for="user in users" :key="user.userId" :value="user.userId">{{ user.displayName }}</option>
          </select>
        </label>
        <button type="button" :disabled="busy" data-testid="setup-member-add" @click="addMember(row.groupCode)">
          {{ t('admin.setup.actors.addMember') }}
        </button>
      </li>
    </ul>

    <label>{{ t('admin.setup.actors.permission') }}
      <select v-model="permission" data-testid="setup-permission">
        <option value="EDIT">{{ t('admin.setup.actors.permissions.EDIT') }}</option>
        <option value="VIEW">{{ t('admin.setup.actors.permissions.VIEW') }}</option>
      </select>
    </label>
    <form @submit.prevent="addExisting">
      <label>{{ t('admin.setup.actors.existing') }}
        <select v-model="existing" required data-testid="setup-existing-group">
          <option value="">—</option>
          <option v-for="group in unused" :key="group.code" :value="group.code">{{ group.label }} ({{ group.code }})</option>
        </select>
      </label>
      <button type="submit" :disabled="busy" data-testid="setup-existing-add">{{ t('admin.setup.actors.add') }}</button>
    </form>
    <form @submit.prevent="createGroup">
      <label>{{ t('admin.setup.actors.newLabel') }}
        <input v-model="newLabel" required data-testid="setup-group-label" />
      </label>
      <label>{{ t('admin.setup.actors.idpGroup') }}
        <input v-model="newIdpGroup" data-testid="setup-group-idp" />
      </label>
      <button type="submit" :disabled="busy" data-testid="setup-group-create">{{ t('admin.setup.actors.create') }}</button>
    </form>

    <p v-if="!canContinue">{{ t('admin.setup.actors.needEditor') }}</p>
    <button type="button" :disabled="!canContinue || busy" data-testid="setup-next" @click="emit('next')">
      {{ t('admin.setup.continue') }}
    </button>
  </div>
</template>

<style scoped>
.warn { color: #8a4b08; }
</style>

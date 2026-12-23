import { activateDocumentTemplate, listDocumentTemplates } from '@/api/admin'
import { listAllDossierTypes } from '@/api/dossierTypes'
import { activateNotificationTemplate, listNotificationTemplates } from '@/api/notificationTemplates'
import { listAllPages } from '@/api/page'
import type { ParcoursDefinition } from '@/api/parcours'
import { getDeployedBpmnXml } from '@/api/workflows'
import type { DossierType } from '@/api/types'

export type TemplateKind = 'document' | 'notification'

/** Un brouillon de modèle qu'une étape du parcours désigne, plus récent que la version active. */
export interface PendingTemplate {
  kind: TemplateKind
  id: string
  key: string
  label: string
  variant: string | null
  locale: string | null
  version: number
  author: string | null
  /** Version active de même variante et langue, que l'activation remplace. */
  replaces: number | null
  /** Le modèle a déjà une version active : activer ce brouillon change ce que d'autres peuvent recevoir. */
  keyInUse: boolean
  /** Libellés des autres types de dossier qui utilisent ce modèle. */
  usedBy: string[]
}

interface Version {
  id: string
  variantKey: string | null
  locale: string | null
  version: number
  status: string
  label: string
  updatedBy: string | null
}

const PARAM = { document: 'documentType', notification: 'notificationTemplate' } as const

function versionsOf(kind: TemplateKind, key: string): Promise<Version[]> {
  return listAllPages<Version>((page, size) =>
    kind === 'document' ? listDocumentTemplates(key, false, { page, size }) : listNotificationTemplates({ page, size }, key),
  )
}

function pending(kind: TemplateKind, key: string, versions: Version[]): PendingTemplate[] {
  const keyInUse = versions.some((v) => v.status === 'ACTIVE')
  const groups = new Map<string, Version[]>()
  for (const v of versions) {
    const combination = `${v.variantKey ?? ''}\n${v.locale ?? ''}`
    groups.set(combination, [...(groups.get(combination) ?? []), v])
  }
  return [...groups.values()].flatMap((group) => {
    const active = group.find((v) => v.status === 'ACTIVE')
    const draft = group.filter((v) => v.status === 'DRAFT').sort((a, b) => b.version - a.version)[0]
    // Un brouillon plus ancien que la version active est abandonné : l'activer reviendrait en arrière.
    if (!draft || (active && draft.version < active.version)) return []
    return [{
      kind, key, keyInUse, usedBy: [], id: draft.id, label: draft.label || key, variant: draft.variantKey,
      locale: draft.locale, version: draft.version, author: draft.updatedBy, replaces: active?.version ?? null,
    }]
  })
}

function usedIn(xml: string, kind: TemplateKind, key: string): boolean {
  const doc = new DOMParser().parseFromString(xml, 'application/xml')
  return Array.from(doc.getElementsByTagName('*')).some((element) =>
    Array.from(element.attributes).some((a) => a.localName.replace(/^.*:/, '') === PARAM[kind] && a.value === key),
  )
}

/** Les autres types dont le processus publié, ou la liste des modèles autorisés, désigne ce modèle. */
async function addUsages(plan: PendingTemplate[], type: DossierType) {
  const inUse = plan.filter((p) => p.keyInUse)
  if (!inUse.length) return
  const others = (await listAllDossierTypes()).filter((other) => other.code !== type.code)
  const processes = new Map<string, Promise<string | null>>()
  for (const other of others) {
    if (!processes.has(other.workflowKey)) processes.set(other.workflowKey, getDeployedBpmnXml(other.workflowKey))
  }
  for (const item of inUse) {
    for (const other of others) {
      const xml = await processes.get(other.workflowKey)
      const allowed = item.kind === 'document' && (other.documentTemplateKeys ?? []).includes(item.key)
      if (allowed || (xml && usedIn(xml, item.kind, item.key))) item.usedBy.push(other.label)
    }
  }
}

export async function planTemplates(definition: ParcoursDefinition, type: DossierType): Promise<PendingTemplate[]> {
  const wanted = new Map<string, [TemplateKind, string]>()
  for (const step of definition.steps) {
    const kind = step.kind === 'DOCUMENT' ? 'document' : step.kind === 'NOTIFY' ? 'notification' : null
    const key = kind ? step.params[PARAM[kind]] : undefined
    if (kind && key) wanted.set(`${kind}:${key}`, [kind, key])
  }
  const plan = (await Promise.all([...wanted.values()].map(async ([kind, key]) => pending(kind, key, await versionsOf(kind, key))))).flat()
  await addUsages(plan, type)
  return plan
}

export async function activate(item: PendingTemplate): Promise<void> {
  if (item.kind === 'document') await activateDocumentTemplate(item.id)
  else await activateNotificationTemplate(item.id)
}

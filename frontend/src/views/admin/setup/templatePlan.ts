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
  updatedAt: string
  /** Version active de même variante et langue, que l'activation remplace. */
  replaces: number | null
  /** Le modèle a déjà été en service (version active ou archivée) : son activation demande un geste. */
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
  updatedAt: string
}

/** Une étape qui désigne un modèle, avec la langue et la variante écrites dans le parcours. */
export interface TemplateUse {
  kind: TemplateKind
  key: string
  stepName: string
  variant: string | null
  locale: string | null
}

export interface TemplatePlan {
  drafts: PendingTemplate[]
  uses: TemplateUse[]
  /** Combinaisons (variante, langue) déjà actives, par `kind:key`. */
  active: Record<string, Array<{ variant: string | null; locale: string | null }>>
}

const PARAM = { document: 'documentType', notification: 'notificationTemplate' } as const
const VARIANT = { document: 'documentVariant', notification: 'notificationVariant' } as const
const LOCALE = { document: 'documentLocale', notification: 'notificationLocale' } as const

function versionsOf(kind: TemplateKind, key: string): Promise<Version[]> {
  return listAllPages<Version>((page, size) =>
    kind === 'document' ? listDocumentTemplates(key, false, { page, size }) : listNotificationTemplates({ page, size }, key),
  )
}

function pending(kind: TemplateKind, key: string, versions: Version[]): PendingTemplate[] {
  const keyInUse = versions.some((v) => v.status !== 'DRAFT')
  const groups = new Map<string, Version[]>()
  for (const v of versions) {
    const combination = `${v.variantKey ?? ''}\n${v.locale ?? ''}`
    groups.set(combination, [...(groups.get(combination) ?? []), v])
  }
  return [...groups.values()].flatMap((group) => {
    const active = group.find((v) => v.status === 'ACTIVE')
    const draft = group.filter((v) => v.status === 'DRAFT').sort((a, b) => b.version - a.version)[0]
    // Un brouillon plus ancien qu'une version déjà publiée est abandonné : l'activer reviendrait en arrière, ou
    // remettrait en service un modèle retiré.
    if (!draft || group.some((v) => v.status !== 'DRAFT' && v.version > draft.version)) return []
    return [{
      kind, key, keyInUse, usedBy: [], id: draft.id, label: draft.label || key, variant: draft.variantKey,
      locale: draft.locale, version: draft.version, author: draft.updatedBy, updatedAt: draft.updatedAt, replaces: active?.version ?? null,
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

/** Valeur connue à la conception ; une valeur tirée d'une variable ne l'est qu'à l'exécution. */
const literal = (value: string | undefined) => (value?.trim() ? value.trim() : null)

export async function planTemplates(definition: ParcoursDefinition, type: DossierType): Promise<TemplatePlan> {
  const uses: TemplateUse[] = []
  for (const step of definition.steps) {
    const kind = step.kind === 'DOCUMENT' ? 'document' : step.kind === 'NOTIFY' ? 'notification' : null
    const key = kind ? step.params[PARAM[kind]] : undefined
    if (kind && key) {
      uses.push({ kind, key, stepName: step.label || step.id, variant: literal(step.params[VARIANT[kind]]), locale: literal(step.params[LOCALE[kind]]) })
    }
  }
  const wanted = new Map(uses.map((use) => [`${use.kind}:${use.key}`, use]))
  const active: TemplatePlan['active'] = {}
  const drafts = (await Promise.all([...wanted].map(async ([id, { kind, key }]) => {
    const versions = await versionsOf(kind, key)
    active[id] = versions.filter((v) => v.status === 'ACTIVE').map((v) => ({ variant: v.variantKey, locale: v.locale }))
    return pending(kind, key, versions)
  }))).flat()
  await addUsages(drafts, type)
  return { drafts, uses, active }
}

/** Les brouillons que la mise en service activera : les modèles neufs, et ceux que l'administrateur a cochés. */
export const toActivate = (plan: TemplatePlan, chosen: string[]) =>
  plan.drafts.filter((d) => !d.keyInUse || chosen.includes(d.id))

/**
 * Les étapes qui ne trouveraient aucun modèle à l'exécution, selon la cascade du serveur : (variante, langue),
 * (variante, sans langue), (sans variante, langue), (sans rien). Une valeur `variable:` n'est pas jugée.
 */
export function unresolved(plan: TemplatePlan, chosen: string[]): TemplateUse[] {
  const activated = toActivate(plan, chosen)
  return plan.uses.filter((use) => {
    if (use.variant?.startsWith('variable:') || use.locale?.startsWith('variable:')) return false
    const available = [
      ...(plan.active[`${use.kind}:${use.key}`] ?? []),
      ...activated.filter((d) => d.kind === use.kind && d.key === use.key),
    ]
    return !available.some((a) => (a.variant === null || a.variant === use.variant) && (a.locale === null || a.locale === use.locale))
  })
}

/** Ce qui a été montré à l'administrateur : un écart impose de relire avant d'activer. */
export const fingerprint = (plan: TemplatePlan) =>
  JSON.stringify([
    plan.drafts.map((d) => [d.id, d.updatedAt, d.keyInUse, d.replaces]).sort(),
    Object.entries(plan.active).map(([id, list]) => [id, list.map((a) => `${a.variant}/${a.locale}`).sort()]).sort(),
  ])

export async function activate(item: PendingTemplate): Promise<void> {
  if (item.kind === 'document') await activateDocumentTemplate(item.id)
  else await activateNotificationTemplate(item.id)
}

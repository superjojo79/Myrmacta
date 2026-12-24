import { listTaskQuestionSchemas } from '@/api/taskQuestionSchemas'
import { listAllPages } from '@/api/page'
import { getDeployedDmnXml, getDmnDraft } from '@/api/workflows'
import type { FieldDefinition, TaskQuestionSchema } from '@/api/types'
import { isVariablePath } from '@/templateEditor/variableCatalog'
import type { Suggestion, SuggestionGroup } from './suggestions'

// Variables lisibles hors des règles JSONata : modèles de documents (Thymeleaf), tables DMN, sorties de décisions.

/** Un champ de dossier tel qu'un modèle de document le lit : `dossierFields.<nom>` (valeurs au démarrage du processus). */
export interface TemplateFields {
  scalars: Suggestion[]
  lists: Array<{ path: string; label: string; itemFields: Suggestion[] }>
}

// Valeurs structurées : un modèle lit leurs parties ; seul un montant s'écrit aussi en entier.
const PARTS: Partial<Record<FieldDefinition['type'], string[]>> = {
  MONEY: ['amount', 'currency'],
  EXTERNAL_REF: ['system', 'id', 'label'],
}

/** Sans `required`, ou sous condition, la valeur peut manquer : le rendu du PDF échoue alors. */
const optional = (f: FieldDefinition) => !f.required || !!f.visibleWhen || !!f.formula

function leaves(field: FieldDefinition, path: string, title: string, optionalMark: string): Suggestion[] {
  const mark = optional(field) ? ` — ${optionalMark}` : ''
  const parts = PARTS[field.type]
  if (!parts) return [{ value: path, label: `${title}${mark}` }]
  // La devise accompagne le montant ; le libellé d'une référence externe est facultatif.
  const each = parts.map((part) => ({ value: `${path}.${part}`, label: `${title} › ${part}${mark}` }))
  // Un montant entier s'écrit « 250,00 EUR » (registre §190) : c'est lui qu'on propose d'abord.
  return field.type === 'MONEY' ? [{ value: path, label: `${title}${mark}` }, ...each] : each
}

const titleOf = (f: FieldDefinition) => `${f.label || f.name} (${f.name})`
// Un champ sensible n'est pas proposé : il finirait en clair dans un PDF. Un fichier n'est qu'une référence technique.
const printable = (f: FieldDefinition) => !f.sensitive && f.type !== 'FILE' && isVariablePath(f.name)

export function templateFields(definitions: FieldDefinition[], optionalMark: string): TemplateFields {
  const out: TemplateFields = { scalars: [], lists: [] }
  for (const field of definitions.filter(printable)) {
    const path = `dossierFields.${field.name}`
    if (field.type === 'REPEATABLE_GROUP') {
      out.lists.push({
        path,
        label: titleOf(field),
        itemFields: (field.fields ?? []).filter(printable).flatMap((sub) => leaves(sub, sub.name, titleOf(sub), optionalMark)),
      })
    } else {
      out.scalars.push(...leaves(field, path, titleOf(field), optionalMark))
    }
  }
  return out
}

function sampleValue(field: FieldDefinition): unknown {
  const label = field.label || field.name
  switch (field.type) {
    case 'NUMBER':
      return 100
    case 'BOOLEAN':
      return true
    case 'DATE':
      return '2026-01-31'
    case 'SELECT':
      return field.options?.[0] ?? label
    case 'MONEY':
      return { amount: '100.00', currency: 'EUR' }
    case 'EXTERNAL_REF':
      return { system: 'exemple', id: 'ID-001', label }
    case 'REPEATABLE_GROUP':
      return [sampleObject(field.fields ?? [])]
    default:
      return label
  }
}

const sampleObject = (definitions: FieldDefinition[]) =>
  Object.fromEntries(definitions.filter(printable).map((f) => [f.name, sampleValue(f)]))

/** Variables d'exemple complétées des champs du type ; une valeur déjà saisie n'est jamais remplacée. */
export function withSampleFields(current: Record<string, unknown>, definitions: FieldDefinition[]): Record<string, unknown> {
  const existing = current.dossierFields
  const kept = existing && typeof existing === 'object' && !Array.isArray(existing) ? existing : {}
  return { ...current, dossierFields: { ...sampleObject(definitions), ...kept } }
}

export function loadFormSchemas(): Promise<TaskQuestionSchema[]> {
  return listAllPages((page, size) => listTaskQuestionSchemas({ page, size }))
}

// Une entrée de table est un nom nu en ASCII (contrôle au déploiement) : un autre nom serait refusé.
const DMN_INPUT = /^[A-Za-z_][A-Za-z0-9_]*$/

/** Réponses de formulaire utilisables en entrée d'une table, par formulaire ; `value` : `<formulaire>\n<variable>`. */
export function formGroups(schemas: TaskQuestionSchema[]): SuggestionGroup[] {
  return schemas.map((s) => ({
    label: `${s.label} (${s.schemaKey})`,
    items: s.fieldDefinitions.filter((f) => DMN_INPUT.test(f.name)).map((f) => ({ value: `${s.schemaKey}\n${f.name}`, label: titleOf(f) })),
  }))
}

/**
 * Sorties d'une table de décision, posées sous leur nom comme variables du process. Une table à résultats multiples
 * (`COLLECT`) pose une liste sous l'id de la décision : rien à proposer.
 */
export function decisionOutputs(xml: string): string[] {
  const doc = new DOMParser().parseFromString(xml, 'application/xml')
  const table = doc.getElementsByTagNameNS('*', 'decisionTable')[0]
  if (!table || table.getAttribute('hitPolicy') === 'COLLECT') return []
  return Array.from(table.getElementsByTagNameNS('*', 'output'))
    .map((o) => o.getAttribute('name')?.trim() ?? '')
    .filter(isVariablePath)
}

/** Sorties des tables citées ; la version déployée fait foi, à défaut le brouillon. Une table illisible est ignorée. */
export async function loadDecisionOutputs(keys: string[]): Promise<Record<string, string[]>> {
  const entries = await Promise.all(
    [...new Set(keys)].map(async (key): Promise<[string, string[]]> => {
      try {
        const xml = (await getDeployedDmnXml(key)) ?? (await getDmnDraft(key))?.xml
        return [key, xml ? decisionOutputs(xml) : []]
      } catch {
        return [key, []]
      }
    }),
  )
  return Object.fromEntries(entries)
}

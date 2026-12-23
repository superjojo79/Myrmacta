import { listAllDossierTypes } from '@/api/dossierTypes'
import { listAllPages } from '@/api/page'
import { listTaskQuestionSchemas } from '@/api/taskQuestionSchemas'
import type { FieldDefinition } from '@/api/types'
import { insertAt } from '@/components/parcours/fieldMapping'
import { languageGroups, ruleFieldItems } from '@/components/expression/suggestions'
import { i18n } from '@/i18n'
import { recognizeBlock } from './recognizeBlock'
import type { BlockParameter, BuildingBlock } from './types'

// Menu « Insérer une variable » du panneau « Brique » : ce qu'un paramètre peut lire, déduit du diagramme ouvert et des
// types de dossier qui démarrent ce process. Aucune dépendance au panneau : testé à part.

/** `cursor` : au curseur ; `replace` : la valeur entière ; `line` : nouvelle ligne ; `list` : à la suite, séparé par une virgule. */
export type InsertMode = 'cursor' | 'replace' | 'line' | 'list'
export interface InsertItem {
  label: string
  snippet: string
  mode: InsertMode
}
export interface InsertGroup {
  label: string
  items: InsertItem[]
}
export interface VariableData {
  fields: FieldDefinition[]
  schemaFields: Record<string, string[]>
}

// Même forme que les sources `variable:<nom>` acceptées au déploiement (BlockAttributeRules).
const VARIABLE_NAME = /^[A-Za-z][A-Za-z0-9_]{0,59}$/

// Variables posées par les delegates : noms fixes, ou lus dans l'attribut littéral de la brique.
const FIXED_RESULTS: Record<string, string[]> = {
  'generate-document': ['generatedDocumentId'],
  'compute-deadline': ['echeance', 'echeanceRappel', 'echeanceDepassee'],
  'route-mail': ['routageResultat', 'routageMotif', 'dossierMetierId', 'dossierMetierReference'],
  'attach-to-thread': [
    'filResultat', 'filDossierId', 'filDossierReference', 'filMotif', 'filReponseWorkflow', 'filReponseDossierId',
    'filReponseMotif',
  ],
  'ebox-send': [
    'eboxIssue', 'eboxLivraison', 'eboxSecoursRequis', 'eboxVoieSecours', 'eboxEnvoiMessageId', 'eboxEnvoiRejoue',
  ],
  'ebox-action-done': ['eboxActionExecutee'],
  'ebox-move': ['eboxClasse', 'eboxDejaClasse'],
}
const NAMED_RESULTS: Record<string, string[]> = {
  'evaluate-expression': ['formulaResult'],
  'search-dossiers': ['searchCountResult', 'searchFirstReferenceResult'],
  'call-overlay': ['overlayResult'],
}

interface ElementLike {
  businessObject?: unknown
}
type Bo = { $type: string; get(name: string): unknown }

const text = (bo: Bo, name: string) => {
  const value = bo.get(`flowable:${name}`)
  return typeof value === 'string' ? value.trim() : ''
}

/** Clés des tables DMN appelées par le diagramme (`<flowable:field name="decisionTableReferenceKey">`). */
export function diagramDecisionKeys(elements: ElementLike[]): string[] {
  return elements.flatMap((element) => {
    const bo = element.businessObject as Bo | undefined
    if (!bo?.get || bo.$type !== 'bpmn:ServiceTask' || text(bo, 'type') !== 'dmn') return []
    const values = (bo.get('extensionElements') as { values?: Array<Record<string, unknown>> } | undefined)?.values ?? []
    const field = values.find((v) => v.name === 'decisionTableReferenceKey')
    const child = (field?.$children as Array<{ $type: string; $body?: string }> | undefined)?.find((c) => c.$type === 'flowable:string')
    const key = child?.$body ?? field?.stringValue
    return typeof key === 'string' && key.trim() ? [key.trim()] : []
  })
}

/** Variables que le diagramme produit : réponses des formulaires, résultats des briques et sorties des tables DMN. */
export function diagramVariables(
  elements: ElementLike[],
  blocks: BuildingBlock[],
  schemaFields: VariableData['schemaFields'],
  decisions: Record<string, string[]> = {},
): string[] {
  const names = new Set<string>()
  for (const element of elements) {
    const bo = element.businessObject as Bo | undefined
    if (!bo?.get) continue
    if (bo.$type === 'bpmn:UserTask') {
      const formKey = text(bo, 'formKey')
      if (formKey.startsWith('user-question:')) {
        for (const name of schemaFields[formKey.slice('user-question:'.length)] ?? []) names.add(name)
      }
      continue
    }
    const block = recognizeBlock(bo as never, blocks)
    if (!block) continue
    for (const name of FIXED_RESULTS[block.id] ?? []) names.add(name)
    for (const attribute of NAMED_RESULTS[block.id] ?? []) {
      const name = text(bo, attribute)
      if (!name) continue
      names.add(name)
      if (block.id === 'call-overlay') names.add(`${name}Ok`)
    }
  }
  for (const key of diagramDecisionKeys(elements)) for (const name of decisions[key] ?? []) names.add(name)
  return [...names].filter((name) => VARIABLE_NAME.test(name)).sort()
}

const t = (key: string) => i18n.global.t(key)

const EXPRESSIONS = new Set(['formula', 'connectorRequest', 'overlayInput', 'fieldMapping'])
const ANY_SOURCE = new Set(['notificationTo', 'eboxEnvoiLangue'])
const VARIABLE_ONLY = new Set(['notificationVariant', 'notificationLocale'])

const label = (field: FieldDefinition) => `${field.label || field.name} (${field.name})`
const scalar = (fields: FieldDefinition[]) =>
  fields.filter((f) => f.type !== 'REPEATABLE_GROUP' && VARIABLE_NAME.test(f.name))
const group = (title: string, mode: InsertMode, entries: Array<[string, string]>): InsertGroup => ({
  label: title,
  items: entries.map(([snippet, itemLabel]) => ({ snippet, label: itemLabel, mode })),
})

function expressionGroups(data: VariableData, variables: string[], connector: boolean): InsertGroup[] {
  const groups: InsertGroup[] = [
    group(
      t('admin.parcours.expr.fields'),
      'cursor',
      // Mêmes exclusions que le moteur d'exécution : un champ sensible n'est pas exposé.
      ruleFieldItems(data.fields, -1, 'formula')
        .map((s): [string, string] => [s.value, s.label])
        .concat(data.fields.filter((f) => f.formula && !f.sensitive && VARIABLE_NAME.test(f.name))
          .map((f): [string, string] => [`dossier.fields.${f.name}`, label(f)])),
    ),
    group(t('admin.parcours.expr.dossier'), 'cursor', [
      ...['reference', 'label', 'type', 'status'].map(
        (k): [string, string] => [`dossier.${k}`, t(`admin.parcours.expr.dossierKeys.${k}`)],
      ),
      ['now', t('admin.parcours.expr.now')],
    ]),
    group(t('admin.parcours.expr.variables'), 'cursor', variables.map((v) => [`variables.${v}`, v])),
  ]
  if (connector) {
    groups.push(group(t('admin.parcours.expr.connector'), 'cursor', [
      ['connectorResult.json.', t('admin.parcours.expr.connectorJson')],
      ['connectorResult.status', t('admin.parcours.expr.connectorStatus')],
    ]))
  }
  for (const g of languageGroups(t)) groups.push(group(g.label, 'cursor', g.items.map((s) => [s.value, s.label])))
  return groups
}

/** Ce qu'on peut insérer dans ce paramètre ; vide : pas de menu (texte envoyé tel quel, nom de résultat, liste…). */
export function insertGroups(
  parameter: Pick<BlockParameter, 'name' | 'type'>,
  data: VariableData,
  variables: string[],
  connector: boolean,
): InsertGroup[] {
  const { name } = parameter
  const sources = (mode: InsertMode, suffix = '') =>
    group(t('admin.parcours.expr.variables'), mode, variables.map((v) => [`variable:${v}${suffix}`, v]))
  const readable = scalar(data.fields).filter((f) => !f.sensitive)
  let groups: InsertGroup[] = []
  if (EXPRESSIONS.has(name)) {
    groups = expressionGroups(data, variables, connector)
    if (name === 'fieldMapping') {
      groups.unshift(group('Champ à remplir', 'line',
        scalar(data.fields).filter((f) => !f.formula).map((f) => [`${f.name} = `, label(f)])))
    }
  } else if (ANY_SOURCE.has(name)) {
    groups = [
      group(t('admin.parcours.expr.fields'), 'replace', scalar(data.fields).map((f) => [`dossierField:${f.name}`, label(f)])),
      sources('replace'),
    ]
  } else if (VARIABLE_ONLY.has(name) || parameter.type === 'SOURCE_REF' || parameter.type === 'SIGNERS') {
    // Les sources SOURCE_REF ont déjà leur liste « Champ du dossier ».
    groups = [sources('replace')]
  } else if (name === 'searchCriteria') {
    groups = [
      group(t('admin.parcours.expr.fields'), 'line', readable.map((f) => [`${f.name} = dossierField:${f.name}`, label(f)])),
      sources('cursor'),
    ]
  } else if (name === 'precheckRules') {
    groups = [sources('line', ' ')]
  } else if (name === 'precheckFields') {
    groups = [group(t('admin.parcours.expr.fields'), 'list', readable.map((f) => [f.name, label(f)]))]
  }
  return groups.filter((g) => g.items.length)
}

export function applyInsert(current: string, start: number, end: number, snippet: string, mode: InsertMode): string {
  switch (mode) {
    case 'replace':
      return snippet
    case 'line':
      return `${current}${current && !current.endsWith('\n') ? '\n' : ''}${snippet}`
    case 'list': {
      const list = current.replace(/[\s,]+$/, '')
      return list ? `${list}, ${snippet}` : snippet
    }
    default:
      return insertAt(current, start, end, snippet).text
  }
}

// Les listes servent à chaque sélection d'élément : gardées une minute (comme valueSourceResolver), échecs non mémorisés.
const TTL_MS = 60_000
const cache = new Map<string, { at: number; data: Promise<VariableData> }>()

export function resetVariableData(): void {
  cache.clear()
}

export function loadVariableData(processKey: string | null): Promise<VariableData> {
  const key = processKey ?? ''
  const hit = cache.get(key)
  if (hit && Date.now() - hit.at <= TTL_MS) return hit.data
  let failed = false
  const orEmpty = <T>(load: Promise<T[]>): Promise<T[]> =>
    load.catch(() => {
      failed = true
      return []
    })
  const data = Promise.all([
    orEmpty(processKey ? listAllDossierTypes() : Promise.resolve([])),
    orEmpty(listAllPages((page, size) => listTaskQuestionSchemas({ page, size }))),
  ]).then(([types, schemas]) => {
    if (failed) cache.delete(key)
    const fields = new Map<string, FieldDefinition>()
    for (const type of types) {
      if (type.workflowKey !== processKey) continue
      for (const field of type.fieldDefinitions) {
        const known = fields.get(field.name)
        fields.set(field.name, {
          ...field,
          // Plusieurs types peuvent démarrer ce process : le plus restrictif l'emporte.
          sensitive: field.sensitive || known?.sensitive,
          formula: field.formula || known?.formula,
        })
      }
    }
    return {
      fields: [...fields.values()],
      schemaFields: Object.fromEntries(schemas.map((s) => [s.schemaKey, s.fieldDefinitions.map((f) => f.name)])),
    }
  })
  cache.set(key, { at: Date.now(), data })
  return data
}

import type { FieldDefinition } from '@/api/types'

/** Une entrée du menu « Insérer… » : `value` est le texte inséré tel quel, `label` ce qu'on lit dans la liste. */
export interface Suggestion {
  value: string
  label: string
}
export interface SuggestionGroup {
  label: string
  items: Suggestion[]
}

type Translate = (key: string) => string

const OPERATORS = [
  ['=', 'eq'], ['!=', 'ne'], ['>', 'gt'], ['<', 'lt'], ['and', 'and'], ['or', 'or'], ['&', 'concat'], ['? :', 'ternary'], ['in', 'in'],
] as const
const FUNCTIONS = ['$round()', '$sum()', '$count()', '$string()', '$number()', '$uppercase()', '$contains()', '$exists()']

/** Opérateurs et fonctions du JSONata borné, communs à toutes les saisies d'expression. */
export function languageGroups(t: Translate): SuggestionGroup[] {
  return [
    {
      label: t('admin.parcours.expr.operators'),
      items: OPERATORS.map(([value, k]) => ({ value, label: `${value} — ${t(`admin.parcours.expr.ops.${k}`)}` })),
    },
    { label: t('admin.parcours.expr.functions'), items: FUNCTIONS.map((f) => ({ value: f, label: f })) },
  ]
}

// Un nom hors de cette forme ne s'écrit pas dans un chemin sans guillemets : on ne le propose pas.
const PATH_SEGMENT = /^[\p{L}_][\p{L}\p{N}_]*$/u

export type FieldRule = 'formula' | 'visibleWhen' | 'requiredWhen'

/**
 * Champs qu'une règle du champ `index` peut lire — mêmes exclusions que `DossierFieldRules.validateDefinitions` : ni
 * sensible ni calculé ; pour la visibilité et l'obligation, pas un champ lui-même conditionnel. Le champ en cours est écarté.
 */
export function ruleFieldItems(definitions: FieldDefinition[], index: number, rule: FieldRule): Suggestion[] {
  return definitions.flatMap((def, i) => {
    if (i === index || def.sensitive || def.formula || !PATH_SEGMENT.test(def.name)) return []
    if (rule !== 'formula' && def.visibleWhen) return []
    const path = `dossier.fields.${def.name}`
    const own = { value: path, label: `${def.label || def.name} (${def.name})` }
    if (def.type !== 'REPEATABLE_GROUP') return [own]
    const columns = (def.fields ?? [])
      .filter((sub) => !sub.sensitive && PATH_SEGMENT.test(sub.name))
      .map((sub) => ({ value: `${path}.${sub.name}`, label: `${def.label || def.name} › ${sub.label || sub.name} (${sub.name})` }))
    return [own, ...columns]
  })
}

import type { SuggestionGroup } from '@/components/expression/suggestions'
import { isIdentifier } from '@/templateEditor/variableCatalog'
import type { FieldDefinition } from '@/api/types'

/** Variables qu'un gabarit de notification peut écrire : `[[${…}]]`, sur le dossier, ses champs et le processus. */
export function notificationVariableGroups(
  t: (key: string) => string,
  fields: FieldDefinition[],
  variables: string[] = [],
): SuggestionGroup[] {
  const item = (path: string, label: string) => ({ value: `[[\${${path}}]]`, label })
  return [
    {
      label: t('admin.parcours.expr.dossier'),
      items: ['reference', 'label', 'type', 'status'].map((k) => item(`dossier.${k}`, t(`admin.parcours.expr.dossierKeys.${k}`))),
    },
    {
      label: t('admin.notificationTemplates.insert.fields'),
      // Un champ sensible n'est jamais exposé ; un groupe répétable ne s'écrit pas d'un seul `[[…]]`.
      items: fields
        .filter((f) => !f.sensitive && f.type !== 'REPEATABLE_GROUP' && isIdentifier(f.name))
        .map((f) => item(`dossier.fields.${f.name}`, `${f.label} (${f.name})`)),
    },
    { label: t('admin.notificationTemplates.insert.variables'), items: variables.map((path) => item(path, path)) },
  ]
}

import { SelectEntry } from '@bpmn-io/properties-panel'
import type { Element as BpmnElement } from 'bpmn-js/lib/model/Types'

/**
 * Sélecteur dont la liste se charge : liste désactivée qui montre la valeur en place. Jamais un champ de saisie,
 * sinon ce qui y est tapé est perdu quand la liste le remplace.
 */
export function loadingEntry(element: BpmnElement, id: string, label: string, value: string, description?: string) {
  return SelectEntry({
    element,
    id,
    label,
    description,
    disabled: true,
    getValue: () => value,
    setValue: () => undefined,
    getOptions: () => [{ value, label: value ? `${value} (chargement…)` : 'Chargement…' }],
  })
}

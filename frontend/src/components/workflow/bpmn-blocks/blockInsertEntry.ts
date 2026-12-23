import { h } from '@bpmn-io/properties-panel/preact'
import { useEffect, useState } from '@bpmn-io/properties-panel/preact/hooks'
import { useService } from 'bpmn-js-properties-panel'
import type { Element as BpmnElement } from 'bpmn-js/lib/model/Types'
import { getBlocks, getOpenProcessKey } from './blockCatalogHolder'
import { loadDecisionOutputs } from '@/components/expression/variables'
import { applyInsert, diagramDecisionKeys, diagramVariables, insertGroups, loadVariableData, type VariableData } from './bpmnVariables'
import { recognizeBlock } from './recognizeBlock'
import type { BlockParameter } from './types'

// Menu « Insérer une variable… » d'un champ du groupe « Brique ». Un <select> nu plutôt que SelectEntry : celui-ci garde
// l'option choisie affichée, et la même variable ne pourrait pas être insérée deux fois de suite.

export interface InsertTarget {
  /** Identifiant de l'entrée qui porte le champ de saisie (la position du curseur y est lue). */
  fieldId: string
  parameter: Pick<BlockParameter, 'name' | 'type'>
  read: (element: BpmnElement) => string
  write: (element: BpmnElement, value: string) => void
}

interface Registry {
  getAll(): Array<{ businessObject?: unknown }>
}

export function insertEntry(props: { element: BpmnElement }, target: InsertTarget) {
  const { element } = props
  const registry = useService<Registry>('elementRegistry')
  const [data, setData] = useState<VariableData | undefined>(undefined)
  useEffect(() => {
    let alive = true
    loadVariableData(getOpenProcessKey()).then((found) => {
      if (alive) setData(found)
    })
    return () => {
      alive = false
    }
  }, [element.id])
  const elements = registry.getAll()
  const [decisions, setDecisions] = useState<Record<string, string[]>>({})
  const keys = diagramDecisionKeys(elements)
  useEffect(() => {
    let alive = true
    loadDecisionOutputs(keys).then((found) => {
      if (alive) setDecisions(found)
    })
    return () => {
      alive = false
    }
  }, [element.id, keys.join(' ')])
  if (!data) return null

  const connector = elements.some(
    (e) => e.businessObject && recognizeBlock(e.businessObject as never, getBlocks())?.id === 'call-connector',
  )
  const groups = insertGroups(target.parameter, data, diagramVariables(elements, getBlocks(), data.schemaFields, decisions), connector)
  if (!groups.length) return null
  const items = groups.flatMap((g) => g.items)

  const onChange = (event: Event) => {
    const select = event.target as HTMLSelectElement
    const item = select.value ? items[Number(select.value)] : undefined
    select.value = ''
    if (!item) return
    const field = document.getElementById(`bio-properties-panel-${target.fieldId}`) as HTMLInputElement | null
    // Le champ peut avoir une saisie pas encore enregistrée (debounce) : son contenu fait foi.
    const current = field?.value ?? target.read(element)
    const start = field?.selectionStart ?? current.length
    const end = field?.selectionEnd ?? current.length
    target.write(element, applyInsert(current, start, end, item.snippet, item.mode))
  }

  const id = `${target.fieldId}-insert`
  let index = 0
  return h(
    'div',
    { class: 'bio-properties-panel-entry', 'data-entry-id': id },
    h(
      'select',
      {
        id: `bio-properties-panel-${id}`,
        class: 'bio-properties-panel-input',
        'aria-label': 'Insérer une variable',
        onChange,
      },
      h('option', { value: '' }, 'Insérer une variable…'),
      groups.map((g) =>
        h('optgroup', { label: g.label }, g.items.map((item) => h('option', { value: String(index++) }, item.label))),
      ),
    ),
  )
}

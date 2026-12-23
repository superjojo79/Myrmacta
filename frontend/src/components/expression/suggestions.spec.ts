import { describe, expect, it } from 'vitest'
import { languageGroups, ruleFieldItems } from './suggestions'
import type { FieldDefinition } from '@/api/types'

const field = (name: string, over: Partial<FieldDefinition> = {}): FieldDefinition => ({ name, label: name.toUpperCase(), type: 'STRING', required: false, ...over })

const definitions: FieldDefinition[] = [
  field('pays'),
  field('iban', { sensitive: true }),
  field('total', { formula: '1' }),
  field('vat', { visibleWhen: "dossier.fields.pays = 'BE'" }),
  field('lines', {
    type: 'REPEATABLE_GROUP',
    fields: [field('amount'), field('secret', { sensitive: true }), field('bad-name')],
  }),
  field('bad name'),
  field('current'),
  field('nolabel', { label: '' }),
]
const values = (rule: 'formula' | 'visibleWhen' | 'requiredWhen') => ruleFieldItems(definitions, 6, rule).map((s) => s.value)

describe('ruleFieldItems', () => {
  it('offers what a formula may read: no sensitive, computed, current or unwritable field', () => {
    expect(values('formula')).toEqual([
      'dossier.fields.pays',
      'dossier.fields.vat',
      'dossier.fields.lines',
      'dossier.fields.lines.amount',
      'dossier.fields.nolabel',
    ])
  })

  it('also drops conditional fields from visibility and requirement rules', () => {
    for (const rule of ['visibleWhen', 'requiredWhen'] as const) expect(values(rule)).not.toContain('dossier.fields.vat')
  })

  it('labels a field and its columns, falling back to the name', () => {
    const labels = ruleFieldItems(definitions, 6, 'formula').map((s) => s.label)
    expect(labels).toContain('PAYS (pays)')
    expect(labels).toContain('LINES › AMOUNT (amount)')
    expect(labels).toContain('nolabel (nolabel)')
  })
})

describe('languageGroups', () => {
  it('lists operators with their meaning, then functions', () => {
    const [operators, functions] = languageGroups((key) => key)
    expect(operators!.items[0]).toEqual({ value: '=', label: '= — admin.parcours.expr.ops.eq' })
    expect(functions!.items.map((s) => s.value)).toContain('$exists()')
  })
})

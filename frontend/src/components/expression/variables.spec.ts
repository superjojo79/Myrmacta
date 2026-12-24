import { describe, expect, it, vi } from 'vitest'
import { decisionOutputs, formGroups, loadDecisionOutputs, templateFields, withSampleFields } from './variables'
import { getDeployedDmnXml, getDmnDraft } from '@/api/workflows'
import type { FieldDefinition } from '@/api/types'

vi.mock('@/api/workflows', () => ({ getDeployedDmnXml: vi.fn(), getDmnDraft: vi.fn() }))

const field = (name: string, extra: Partial<FieldDefinition> = {}): FieldDefinition => ({
  name, label: name.toUpperCase(), type: 'STRING', required: true, ...extra,
})

describe('templateFields', () => {
  it('reads fields under dossierFields and marks those that may be missing', () => {
    const found = templateFields(
      [field('nom'), field('note', { required: false }), field('total', { formula: '1' }), field('cas', { visibleWhen: 'true' })],
      'facultatif',
    )
    expect(found.scalars).toEqual([
      { value: 'dossierFields.nom', label: 'NOM (nom)' },
      { value: 'dossierFields.note', label: 'NOTE (note) — facultatif' },
      { value: 'dossierFields.total', label: 'TOTAL (total) — facultatif' },
      { value: 'dossierFields.cas', label: 'CAS (cas) — facultatif' },
    ])
  })

  it('never offers sensitive fields, files or names a template cannot write', () => {
    const found = templateFields(
      [field('iban', { sensitive: true }), field('piece', { type: 'FILE' }), field('class'), field('a b')],
      'facultatif',
    )
    expect(found).toEqual({ scalars: [], lists: [] })
  })

  it('offers the parts of structured values and the columns of repeated groups', () => {
    const found = templateFields(
      [
        field('prix', { type: 'MONEY' }),
        field('ref', { type: 'EXTERNAL_REF' }),
        field('lignes', { type: 'REPEATABLE_GROUP', fields: [field('qte', { type: 'NUMBER' }), field('secret', { sensitive: true })] }),
      ],
      'facultatif',
    )
    expect(found.scalars.map((s) => s.value)).toEqual([
      'dossierFields.prix', 'dossierFields.prix.amount', 'dossierFields.prix.currency',
      'dossierFields.ref.system', 'dossierFields.ref.id', 'dossierFields.ref.label',
    ])
    expect(found.lists).toEqual([
      { path: 'dossierFields.lignes', label: 'LIGNES (lignes)', itemFields: [{ value: 'qte', label: 'QTE (qte)' }] },
    ])
  })
})

describe('withSampleFields', () => {
  it('adds one example per type and keeps what was already typed', () => {
    const sample = withSampleFields({ autre: 1, dossierFields: { nom: 'Ada' } }, [
      field('nom'),
      field('n', { type: 'NUMBER' }),
      field('b', { type: 'BOOLEAN' }),
      field('d', { type: 'DATE' }),
      field('s', { type: 'SELECT', options: ['x'] }),
      field('s2', { type: 'SELECT' }),
      field('m', { type: 'MONEY' }),
      field('r', { type: 'EXTERNAL_REF' }),
      field('g', { type: 'REPEATABLE_GROUP', fields: [field('c')] }),
    ])
    expect(sample).toEqual({
      autre: 1,
      dossierFields: {
        nom: 'Ada', n: 100, b: true, d: '2026-01-31', s: 'x', s2: 'S2',
        m: { amount: '100.00', currency: 'EUR' }, r: { system: 'exemple', id: 'ID-001', label: 'R' }, g: [{ c: 'C' }],
      },
    })
  })

  it('replaces a dossierFields that is not an object', () => {
    expect(withSampleFields({ dossierFields: [1] }, [field('nom')])).toEqual({ dossierFields: { nom: 'NOM' } })
  })
})

describe('formGroups', () => {
  it('groups form answers by form', () => {
    const groups = formGroups([
      { id: '1', schemaKey: 'k', label: 'F', fieldDefinitions: [field('ok'), field('a b'), field('priorité')], createdBy: '', updatedBy: '' },
    ])
    expect(groups).toEqual([{ label: 'F (k)', items: [{ value: 'k\nok', label: 'OK (ok)' }] }])
  })
})

const table = (hitPolicy: string) =>
  `<d:definitions xmlns:d="x"><d:decision><d:decisionTable hitPolicy="${hitPolicy}"><d:output name="cible"/><d:output name=" "/><d:output/></d:decisionTable></d:decision></d:definitions>`

describe('decision outputs', () => {
  it('reads the named outputs, and nothing from a multiple-result table or an unreadable file', () => {
    expect(decisionOutputs(table('FIRST'))).toEqual(['cible'])
    expect(decisionOutputs(table('COLLECT'))).toEqual([])
    expect(decisionOutputs('<pas du xml')).toEqual([])
  })

  it('prefers the deployed table, falls back to the draft and ignores failures', async () => {
    vi.mocked(getDeployedDmnXml).mockImplementation(async (key) => {
      if (key === 'ko') throw new Error('403')
      return key === 'deployee' ? table('FIRST') : null
    })
    vi.mocked(getDmnDraft).mockImplementation(async (key) =>
      key === 'brouillon' ? { decisionKey: key, xml: table('UNIQUE'), updatedAt: '', updatedBy: '' } : null,
    )
    await expect(loadDecisionOutputs(['deployee', 'brouillon', 'absente', 'ko', 'deployee'])).resolves.toEqual({
      deployee: ['cible'], brouillon: ['cible'], absente: [], ko: [],
    })
  })
})

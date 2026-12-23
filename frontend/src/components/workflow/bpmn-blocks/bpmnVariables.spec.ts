import { beforeEach, describe, expect, it, vi } from 'vitest'
import { TEST_BLOCKS, param } from './testCatalog'
import {
  applyInsert,
  diagramDecisionKeys,
  diagramVariables,
  insertGroups,
  loadVariableData,
  resetVariableData,
  type VariableData,
} from './bpmnVariables'

const api = vi.hoisted(() => ({ types: vi.fn(), schemas: vi.fn() }))
vi.mock('@/api/dossierTypes', () => ({ listAllDossierTypes: api.types }))
vi.mock('@/api/taskQuestionSchemas', () => ({ listTaskQuestionSchemas: api.schemas }))

function bo(type: string, attrs: Record<string, unknown>) {
  return { businessObject: { $type: type, get: (k: string) => attrs[k], $instanceOf: (t: string) => t === type } }
}

const blocks = [
  ...TEST_BLOCKS,
  ...['evaluate-expression:businessExpressionTask', 'call-overlay:overlayCallTask', 'compute-deadline:computeDeadlineTask'].map(
    (entry) => {
      const [id, delegate] = entry.split(':')
      return {
        ...TEST_BLOCKS[0],
        id,
        marker: { delegate, serviceTaskType: null, formKeyPrefix: null, portalRecipient: false },
        parameters: [],
      }
    },
  ),
]
const service = (delegate: string, attrs: Record<string, unknown> = {}) =>
  bo('bpmn:ServiceTask', { 'flowable:delegateExpression': `\${${delegate}}`, ...attrs })

const data: VariableData = {
  fields: [
    { name: 'montant', label: 'Montant', type: 'NUMBER', required: false },
    { name: 'niss', label: 'NISS', type: 'STRING', required: false, sensitive: true },
    { name: 'total', label: 'Total', type: 'NUMBER', required: false, formula: '1' },
    {
      name: 'lignes',
      label: 'Lignes',
      type: 'REPEATABLE_GROUP',
      required: false,
      fields: [{ name: 'prix', label: 'Prix', type: 'NUMBER', required: false }],
    },
    { name: 'nom-invalide', label: 'X', type: 'STRING', required: false },
  ],
  schemaFields: { avis: ['decision', 'commentaire'] },
}
const variables = ['decision', 'score']
const values = (name: string, type = 'TEXT') =>
  insertGroups(param({ name, type: type as never }), data, variables, true).flatMap((g) => g.items.map((i) => i.snippet))

describe('variables du diagramme', () => {
  it('réunit les réponses des formulaires et les résultats des briques', () => {
    const found = diagramVariables(
      [
        bo('bpmn:UserTask', { 'flowable:formKey': 'user-question:avis' }),
        bo('bpmn:UserTask', { 'flowable:formKey': 'user-question:inconnu' }),
        service('businessExpressionTask', { 'flowable:formulaResult': ' score ' }),
        service('businessExpressionTask', { 'flowable:formulaResult': 'pas valide' }),
        service('dossierSearchTask', { 'flowable:searchCountResult': 'nb', 'flowable:searchFirstReferenceResult': 'premier' }),
        service('overlayCallTask', { 'flowable:overlayResult': 'calcul' }),
        service('documentGenerationTask'),
        service('computeDeadlineTask'),
        { businessObject: undefined },
      ],
      blocks,
      data.schemaFields,
    )
    expect(found).toEqual(
      [
        'calcul', 'calculOk', 'commentaire', 'decision', 'echeance', 'echeanceDepassee', 'echeanceRappel',
        'generatedDocumentId', 'nb', 'premier', 'score',
      ].sort(),
    )
  })
})

describe('propositions par paramètre', () => {
  it('une expression lit les champs non sensibles, les variables, le dossier, le connecteur et le langage', () => {
    const found = values('formula')
    expect(found).toEqual(expect.arrayContaining([
      'dossier.fields.montant', 'dossier.fields.total', 'dossier.fields.lignes.prix', 'dossier.reference', 'now',
      'variables.score', 'connectorResult.json.', '$sum()', '=',
    ]))
    expect(found).not.toContain('dossier.fields.niss')
    expect(found).not.toContain('dossier.fields.nom-invalide')
    expect(insertGroups(param({ name: 'formula' }), data, [], false).flatMap((g) => g.items.map((i) => i.snippet)))
      .not.toContain('connectorResult.json.')
    expect(values('connectorRequest')).toEqual(found)
    expect(values('overlayInput')).toEqual(found)
  })

  it('une correspondance propose aussi les champs à remplir, sans les calculés ni les groupes', () => {
    const found = values('fieldMapping')
    expect(found).toEqual(expect.arrayContaining(['montant = ', 'niss = ', 'dossier.fields.montant']))
    expect(found).not.toContain('total = ')
    expect(found).not.toContain('lignes = ')
  })

  it('un destinataire propose les champs, sensibles compris, et les variables comme sources', () => {
    expect(values('notificationTo')).toEqual([
      'dossierField:montant', 'dossierField:niss', 'dossierField:total', 'variable:decision', 'variable:score',
    ])
    expect(values('eboxEnvoiLangue')).toEqual(values('notificationTo'))
  })

  it('variante, langue et sources déjà dotées d’un choix de champ : variables seules', () => {
    for (const found of [values('notificationVariant'), values('notificationLocale'), values('portalRecipient', 'SOURCE_REF')]) {
      expect(found).toEqual(['variable:decision', 'variable:score'])
    }
  })

  it('critères, règles et champs transmis ont leur propre forme, sans champ sensible', () => {
    expect(values('searchCriteria')).toEqual([
      'montant = dossierField:montant', 'total = dossierField:total', 'variable:decision', 'variable:score',
    ])
    expect(values('precheckRules')).toEqual(['variable:decision ', 'variable:score '])
    expect(values('precheckFields')).toEqual(['montant', 'total'])
  })

  it('rien pour un texte envoyé tel quel ou un autre paramètre', () => {
    for (const name of ['notificationSubject', 'notificationBody', 'formulaResult', 'documentVariant']) {
      expect(values(name)).toEqual([])
    }
  })
})

describe('insertion', () => {
  it('au curseur, en remplaçant, sur une nouvelle ligne ou à la suite d’une liste', () => {
    expect(applyInsert('a + ', 4, 4, 'b', 'cursor')).toBe('a + b')
    expect(applyInsert('ab', 1, 1, 'x', 'cursor')).toBe('a x b')
    expect(applyInsert('ancien', 0, 0, 'variable:a', 'replace')).toBe('variable:a')
    expect(applyInsert('', 0, 0, 'a = ', 'line')).toBe('a = ')
    expect(applyInsert('x = 1\n', 0, 0, 'a = ', 'line')).toBe('x = 1\na = ')
    expect(applyInsert('x = 1', 0, 0, 'a = ', 'line')).toBe('x = 1\na = ')
    expect(applyInsert('', 0, 0, 'nom', 'list')).toBe('nom')
    expect(applyInsert('a, ', 0, 0, 'nom', 'list')).toBe('a, nom')
  })
})

describe('chargement', () => {
  beforeEach(() => {
    resetVariableData()
    api.types.mockReset().mockResolvedValue([
      { workflowKey: 'p', fieldDefinitions: [data.fields[0]] },
      { workflowKey: 'p', fieldDefinitions: [{ ...data.fields[0], sensitive: true }] },
      { workflowKey: 'autre', fieldDefinitions: [data.fields[1]] },
    ])
    api.schemas.mockReset().mockResolvedValue({
      content: [{ schemaKey: 'avis', fieldDefinitions: [data.fields[0]] }],
      totalPages: 1,
      totalElements: 1,
    })
  })

  it('réunit les champs des types de ce process (sensible dès qu’un type le dit) et les schémas, une seule fois', async () => {
    const found = await loadVariableData('p')
    expect(found.fields).toHaveLength(1)
    expect(found.fields[0]).toMatchObject({ name: 'montant', sensitive: true })
    expect(found.schemaFields).toEqual({ avis: ['montant'] })
    await loadVariableData('p')
    expect(api.types).toHaveBeenCalledTimes(1)
  })

  it('un échec laisse des listes vides et sera retenté', async () => {
    api.types.mockRejectedValueOnce(new Error('réseau'))
    expect((await loadVariableData('p')).fields).toEqual([])
    expect((await loadVariableData('p')).fields).toHaveLength(1)
  })

  it('sans process ouvert, pas de champ', async () => {
    expect((await loadVariableData(null)).fields).toEqual([])
  })
})

describe('tables DMN du diagramme', () => {
  const dmn = (field: Record<string, unknown>, type = 'dmn') =>
    bo('bpmn:ServiceTask', { 'flowable:type': type, extensionElements: { values: [{ name: 'decisionTableReferenceKey', ...field }] } })

  it('lit la clé, en élément enfant comme en attribut, des seules tâches DMN', () => {
    const elements = [
      dmn({ $children: [{ $type: 'flowable:string', $body: ' routage ' }] }),
      dmn({ stringValue: 'score' }),
      dmn({ stringValue: 'ignoree' }, 'mail'),
      dmn({}),
      bo('bpmn:ServiceTask', { 'flowable:type': 'dmn' }),
    ]
    expect(diagramDecisionKeys(elements)).toEqual(['routage', 'score'])
  })

  it('ajoute les sorties de ces tables aux variables', () => {
    expect(diagramVariables([dmn({ stringValue: 'score' })], blocks, {}, { score: ['note', 'pas valide'] })).toEqual(['note'])
  })
})

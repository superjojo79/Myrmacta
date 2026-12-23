import axios from 'axios'
import { beforeEach, describe, expect, it, vi } from 'vitest'
import { resetValueSourceCache, resolveValueSource, resolveValueSourceCached } from './valueSourceResolver'
import { listAllDossierTypes } from '@/api/dossierTypes'

vi.mock('axios')
vi.mock('@/api/dossierTypes', () => ({
  listAllDossierTypes: vi.fn().mockResolvedValue([{ code: 'CREDIT', label: 'Crédit' }]),
}))
vi.mock('@/api/workflows', () => ({
  listAllWorkflowTypeConfigs: vi.fn().mockResolvedValue([{ workflowKey: 'credit-flow' }]),
  getWorkflowTypeConfig: vi.fn().mockResolvedValue({
    statusDefinitions: [{ code: 'EN_ANALYSE', label: 'En analyse' }, { code: 'ACCEPTE', label: '' }],
  }),
}))
vi.mock('@/api/taskQuestionSchemas', () => ({
  listTaskQuestionSchemas: vi.fn().mockResolvedValue({
    content: [{ schemaKey: 'demande', label: 'Demande' }],
    page: 0,
    size: 100,
    totalElements: 1,
    totalPages: 1,
  }),
}))

describe('resolveValueSource (S-FE-3, S-FE-4)', () => {
  beforeEach(() => vi.mocked(axios.get).mockReset())

  it.each(['documentTemplates', 'connectorInstances', 'notificationWebhooks', 'eboxSenders'])(
    '%s passe par l’endpoint de références',
    async (source) => {
      vi.mocked(axios.get).mockResolvedValue({ data: [{ value: 'a', label: 'A' }] })
      expect(await resolveValueSource(source)).toEqual([{ value: 'a', label: 'A' }])
      expect(axios.get).toHaveBeenCalledWith(`/api/bpmn-building-blocks/references/${source}`)
    },
  )

  it('utilise les API existantes pour les autres sources', async () => {
    expect(await resolveValueSource('dossierTypes')).toEqual([{ value: 'CREDIT', label: 'Crédit' }])
    expect(await resolveValueSource('workflowTypes')).toEqual([{ value: 'credit-flow', label: 'credit-flow' }])
    expect(await resolveValueSource('questionSchemas')).toEqual([{ value: 'demande', label: 'Demande' }])
  })

  it('les statuts viennent de la configuration du process ouvert', async () => {
    expect(await resolveValueSource('workflowStatuses', { processKey: 'credit-flow' })).toEqual([
      { value: 'EN_ANALYSE', label: 'En analyse' },
      { value: 'ACCEPTE', label: 'ACCEPTE' },
    ])
    expect(await resolveValueSource('workflowStatuses', {})).toBeNull()
  })

  it('résout dmnTables par l’endpoint de références du serveur', async () => {
    vi.mocked(axios.get).mockResolvedValue({ data: [{ value: 'scoring', label: 'scoring (v2)' }] } as never)
    expect(await resolveValueSource('dmnTables')).toEqual([{ value: 'scoring', label: 'scoring (v2)' }])
    expect(axios.get).toHaveBeenCalledWith('/api/bpmn-building-blocks/references/dmnTables')
  })

  it('renvoie null (saisie libre) pour une source inconnue et en cas d’échec réseau', async () => {
    expect(await resolveValueSource('sourceInconnue')).toBeNull()
    vi.mocked(axios.get).mockResolvedValue(null as never) // réponse inexploitable → la déstructuration lève dans le try
    expect(await resolveValueSource('documentTemplates')).toBeNull()
  })
})

describe('resolveValueSourceCached', () => {
  beforeEach(() => {
    vi.mocked(axios.get).mockReset()
    resetValueSourceCache()
  })

  it('ne rappelle pas l’API pour une même source, mais réessaie après un échec', async () => {
    vi.mocked(axios.get).mockResolvedValueOnce(null as never)
    expect(await resolveValueSourceCached('documentTemplates')).toBeNull()
    vi.mocked(axios.get).mockResolvedValue({ data: [{ value: 'a', label: 'A' }] })
    expect(await resolveValueSourceCached('documentTemplates')).toHaveLength(1)
    expect(await resolveValueSourceCached('documentTemplates')).toHaveLength(1)
    expect(axios.get).toHaveBeenCalledTimes(2)
  })

  it('recharge une liste après expiration du cache (M7)', async () => {
    vi.useFakeTimers()
    try {
      vi.mocked(axios.get).mockResolvedValue({ data: [{ value: 'a', label: 'A' }] })
      await resolveValueSourceCached('documentTemplates')
      vi.advanceTimersByTime(30_000)
      await resolveValueSourceCached('documentTemplates')
      expect(axios.get).toHaveBeenCalledTimes(1)
      vi.advanceTimersByTime(60_000)
      await resolveValueSourceCached('documentTemplates')
      expect(axios.get).toHaveBeenCalledTimes(2)
    } finally {
      vi.useRealTimers()
    }
  })
})

describe('connectorOperations (TODO §158)', () => {
  const INSTANCE = '123e4567-e89b-12d3-a456-426614174000'
  beforeEach(() => {
    vi.mocked(axios.get).mockReset()
    resetValueSourceCache()
  })

  it('liste les opérations du contrat actif de l’instance choisie', async () => {
    vi.mocked(axios.get).mockResolvedValue({
      data: { operations: [
        { operationId: 'getUser', method: 'GET', pathTemplate: '/users/{id}', summary: 'Lire' },
        { operationId: 'ping', method: 'GET', pathTemplate: '/ping' },
      ] },
    })

    expect(await resolveValueSource('connectorOperations', { instanceId: INSTANCE })).toEqual([
      { value: 'getUser', label: 'getUser — GET /users/{id} (Lire)' },
      { value: 'ping', label: 'ping — GET /ping' },
    ])
    expect(axios.get).toHaveBeenCalledWith(`/api/connectors/${INSTANCE}/contract`)
  })

  it('sans instance valide, saisie libre et aucun appel réseau', async () => {
    expect(await resolveValueSource('connectorOperations', {})).toBeNull()
    expect(await resolveValueSource('connectorOperations', { instanceId: '../../x' })).toBeNull()
    expect(axios.get).not.toHaveBeenCalled()
  })

  it('une instance sans contrat (404) ou un échec réseau donne la saisie libre', async () => {
    vi.mocked(axios.get).mockRejectedValue(new Error('404'))

    expect(await resolveValueSource('connectorOperations', { instanceId: INSTANCE })).toBeNull()
  })

  it('le cache est propre à chaque instance', async () => {
    vi.mocked(axios.get).mockResolvedValue({ data: { operations: [{ operationId: 'a', method: 'GET', pathTemplate: '/a' }] } })
    const other = '223e4567-e89b-12d3-a456-426614174000'

    await resolveValueSourceCached('connectorOperations', { instanceId: INSTANCE })
    await resolveValueSourceCached('connectorOperations', { instanceId: INSTANCE })
    await resolveValueSourceCached('connectorOperations', { instanceId: other })

    expect(axios.get).toHaveBeenCalledTimes(2)
  })
})


describe('resolveValueSource : sources des listes de l’éditeur (§179)', () => {
  beforeEach(() => vi.mocked(axios.get).mockReset())

  it('les groupes viennent de la liste ouverte à tous', async () => {
    vi.mocked(axios.get).mockResolvedValue({ data: [{ code: 'RH', label: 'Ressources humaines' }] })
    expect(await resolveValueSource('userGroups')).toEqual([{ value: 'RH', label: 'Ressources humaines (RH)' }])
    expect(axios.get).toHaveBeenCalledWith('/api/user-group-options')
  })

  it('les formulaires de tâche : les deux formulaires fixes et les questions', async () => {
    expect((await resolveValueSource('formKeys'))!.map((o) => o.value)).toEqual([
      'dossier-fields',
      'document-generation',
      'user-question:demande',
    ])
  })

  it('les champs du dossier sont ceux des types qui démarrent le process ouvert', async () => {
    const field = (name: string, type = 'STRING') => ({ name, label: name.toUpperCase(), type })
    vi.mocked(listAllDossierTypes).mockResolvedValue([
      { code: 'A', label: 'A', workflowKey: 'credit', fieldDefinitions: [field('email'), field('lignes', 'REPEATABLE_GROUP')] },
      { code: 'B', label: 'B', workflowKey: 'autre', fieldDefinitions: [field('autre')] },
    ] as never)
    expect(await resolveValueSource('dossierFields', { processKey: 'credit' })).toEqual([
      { value: 'dossierField:email', label: 'EMAIL (email)' },
    ])
    expect(await resolveValueSource('dossierFields', { processKey: 'inconnu' })).toBeNull()
    expect(await resolveValueSource('dossierFields')).toBeNull()
  })
})

it('une réponse de références qui n’est pas une liste laisse la saisie libre', async () => {
  vi.mocked(axios.get).mockResolvedValue({ data: '<!doctype html>' })
  expect(await resolveValueSource('dmnTables')).toBeNull()
})

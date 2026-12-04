import { beforeEach, describe, expect, it, vi } from 'vitest'
import * as workflows from '@/api/workflows'
import { i18n } from '@/i18n'
import { useDmnEvaluation } from './useDmnEvaluation'

vi.mock('@/api/workflows')

const problem = (detail?: string) => ({ response: { data: detail ? { detail } : { title: 't' }, status: 400 } })

beforeEach(() => {
  vi.resetAllMocks()
})

describe('useDmnEvaluation', () => {
  it('démarre vide', () => {
    const d = useDmnEvaluation()
    expect(d.versions.value).toEqual([])
    expect(d.evaluation.value).toBeNull()
    expect(d.report.value).toBeNull()
    expect(d.redeployed.value).toBeNull()
    expect(d.error.value).toBeNull()
    expect(d.pendingRedeployVersion.value).toBeNull()
    expect(d.loading.value).toBe(false)
  })

  it('charge les versions avec loading, et vide la liste en cas d’échec', async () => {
    const d = useDmnEvaluation()
    const seen: boolean[] = []
    vi.mocked(workflows.listDecisionTableVersions).mockImplementationOnce(async () => {
      seen.push(d.loading.value)
      return [{ version: 2 }] as never
    })
    await d.loadVersions('k')
    expect(seen).toEqual([true])
    expect(workflows.listDecisionTableVersions).toHaveBeenCalledWith('k')
    expect(d.versions.value).toEqual([{ version: 2 }])
    expect(d.loading.value).toBe(false)
    expect(d.error.value).toBeNull()

    vi.mocked(workflows.listDecisionTableVersions).mockRejectedValueOnce(problem('KO'))
    await d.loadVersions('k')
    expect(d.versions.value).toEqual([])
    expect(d.error.value).toBe('KO')
    expect(d.loading.value).toBe(false)

    vi.mocked(workflows.listDecisionTableVersions).mockRejectedValueOnce(problem())
    await d.loadVersions('k')
    expect(d.error.value).toBe(i18n.global.t('common.errors2.history'))
    expect(d.error.value).not.toBe('')
  })

  it.each(['[]', 'null', '3', '"x"', 'pas du json'])('refuse l’entrée %s', async (raw) => {
    const d = useDmnEvaluation()
    d.error.value = null
    await d.evaluate('k', raw, null)
    expect(d.error.value).toBe(i18n.global.t('common.errors2.inputsObject'))
    expect(d.error.value).not.toBe('')
    expect(workflows.evaluateDecision).not.toHaveBeenCalled()
    expect(d.loading.value).toBe(false)
  })

  it('évalue un objet, avec loading, puis remonte l’erreur du serveur', async () => {
    const d = useDmnEvaluation()
    const seen: boolean[] = []
    vi.mocked(workflows.evaluateDecision).mockImplementationOnce(async () => {
      seen.push(d.loading.value)
      return { outputs: 1 } as never
    })
    await d.evaluate('k', '{"a":1}', 3)
    expect(seen).toEqual([true])
    expect(workflows.evaluateDecision).toHaveBeenCalledWith('k', { a: 1 }, 3)
    expect(d.evaluation.value).toEqual({ outputs: 1 })
    expect(d.loading.value).toBe(false)

    vi.mocked(workflows.evaluateDecision).mockRejectedValueOnce(problem('refus'))
    await d.evaluate('k', '{}', null)
    expect(d.evaluation.value).toBeNull()
    expect(d.error.value).toBe('refus')
    expect(d.loading.value).toBe(false)

    vi.mocked(workflows.evaluateDecision).mockRejectedValueOnce(problem())
    await d.evaluate('k', '{}', null)
    expect(d.error.value).toBe(i18n.global.t('common.errors.evaluate'))
    expect(d.error.value).not.toBe('')
  })

  it('exécute un jeu de tests CSV, sans lire de JSON', async () => {
    const d = useDmnEvaluation()
    vi.mocked(workflows.testDecisionCsv).mockResolvedValue({ passed: 1 } as never)
    await d.runSuite('k', new File(['a;b'], 'CASES.CSV'), 2)
    expect(workflows.testDecisionCsv).toHaveBeenCalledWith('k', 'a;b', 2)
    expect(workflows.testDecisionJson).not.toHaveBeenCalled()
    expect(d.report.value).toEqual({ passed: 1 })
    expect(d.loading.value).toBe(false)
  })

  it('exécute un jeu de tests JSON avec ses cas', async () => {
    const d = useDmnEvaluation()
    const seen: boolean[] = []
    vi.mocked(workflows.testDecisionJson).mockImplementationOnce(async () => {
      seen.push(d.loading.value)
      return { passed: 2 } as never
    })
    await d.runSuite('k', new File([JSON.stringify({ cases: [{ n: 1 }] })], 'c.json'), null)
    expect(seen).toEqual([true])
    expect(workflows.testDecisionJson).toHaveBeenCalledWith('k', [{ n: 1 }], null)
    expect(workflows.testDecisionCsv).not.toHaveBeenCalled()
    expect(d.report.value).toEqual({ passed: 2 })
    expect(d.error.value).toBeNull()
    expect(d.loading.value).toBe(false)
  })

  it.each([
    ['json illisible', '{pas json'],
    ['sans cases', '{"x":1}'],
    ['cases non tableau', '{"cases":3}'],
    ['tableau', '[1]'],
    ['null', 'null'],
    ['nombre', '5'],
  ])('signale un jeu JSON invalide : %s', async (_label, content) => {
    const d = useDmnEvaluation()
    await d.runSuite('k', new File([content], 'c.json'), null)
    expect(workflows.testDecisionJson).not.toHaveBeenCalled()
    expect(d.report.value).toBeNull()
    expect(d.error.value).not.toBeNull()
    expect(d.error.value).not.toBe('')
    expect(d.loading.value).toBe(false)
  })

  it('distingue un JSON illisible d’une erreur serveur', async () => {
    const d = useDmnEvaluation()
    await d.runSuite('k', new File(['{oups'], 'c.json'), null)
    expect(d.error.value).toBe('Jeu de tests JSON illisible.')

    vi.mocked(workflows.testDecisionJson).mockRejectedValueOnce(problem('serveur'))
    await d.runSuite('k', new File(['{"cases":[]}'], 'c.json'), null)
    expect(d.error.value).toBe('serveur')

    vi.mocked(workflows.testDecisionJson).mockRejectedValueOnce(problem())
    await d.runSuite('k', new File(['{"cases":[]}'], 'c.json'), null)
    expect(d.error.value).toBe(i18n.global.t('common.errors.suite'))
    expect(d.error.value).not.toBe('')

    // « cases » absent : message par défaut de l'erreur, pas celui du JSON illisible
    await d.runSuite('k', new File(['{"x":1}'], 'c.json'), null)
    expect(d.error.value).not.toBe('Jeu de tests JSON illisible.')
    expect(d.error.value).toBe('cases manquants')
  })

  it('efface l’erreur et le rapport précédents au lancement d’un jeu', async () => {
    const d = useDmnEvaluation()
    d.error.value = 'ancienne'
    d.report.value = { passed: 9 } as never
    vi.mocked(workflows.testDecisionCsv).mockImplementationOnce(async () => {
      expect(d.error.value).toBeNull()
      expect(d.report.value).toBeNull()
      expect(d.loading.value).toBe(true)
      return { passed: 1 } as never
    })
    await d.runSuite('k', new File(['x'], 'a.csv'), null)
  })

  it('demande, annule puis confirme un redéploiement', async () => {
    const d = useDmnEvaluation()
    d.error.value = 'ancienne'
    d.askRedeploy(4)
    expect(d.pendingRedeployVersion.value).toBe(4)
    expect(d.error.value).toBeNull()
    d.cancelRedeploy()
    expect(d.pendingRedeployVersion.value).toBeNull()

    // rien à confirmer
    await d.confirmRedeploy('k')
    expect(workflows.redeployDecisionTable).not.toHaveBeenCalled()
    expect(d.loading.value).toBe(false)

    d.askRedeploy(0)
    const seen: boolean[] = []
    vi.mocked(workflows.redeployDecisionTable).mockImplementationOnce(async () => {
      seen.push(d.loading.value)
      return { version: 5 } as never
    })
    vi.mocked(workflows.listDecisionTableVersions).mockResolvedValue([{ version: 5 }] as never)
    await d.confirmRedeploy('k')
    expect(seen).toEqual([true])
    expect(workflows.redeployDecisionTable).toHaveBeenCalledWith('k', 0)
    expect(d.redeployed.value).toEqual({ version: 5 })
    expect(d.pendingRedeployVersion.value).toBeNull()
    expect(d.versions.value).toEqual([{ version: 5 }])
    expect(d.loading.value).toBe(false)
  })

  it('garde la demande en cas d’échec de redéploiement', async () => {
    const d = useDmnEvaluation()
    d.askRedeploy(2)
    vi.mocked(workflows.redeployDecisionTable).mockRejectedValueOnce(problem('non'))
    await d.confirmRedeploy('k')
    expect(d.error.value).toBe('non')
    expect(d.pendingRedeployVersion.value).toBe(2)
    expect(d.loading.value).toBe(false)

    vi.mocked(workflows.redeployDecisionTable).mockRejectedValueOnce(problem())
    await d.confirmRedeploy('k')
    expect(d.error.value).toBe(i18n.global.t('common.errors.redeploy'))
    expect(d.error.value).not.toBe('')
  })
})

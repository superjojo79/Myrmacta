import { listAllDossierTypes } from '@/api/dossierTypes'
import { listPendingDrafts } from '@/api/drafts'
import { listParcours } from '@/api/parcours'
import { getBpmnDeploymentInfo, listAllWorkflowTypeConfigs } from '@/api/workflows'
import { camelFrom, firstFree } from './keys'

/** Identifiants BPMN que le compilateur de parcours se réserve. */
const RESERVED = ['start', 'end']

/**
 * Une clé de processus que rien n'utilise : publier sur une clé existante remplacerait le processus d'un autre type.
 * Une liste qui ne répond pas fait échouer la création plutôt que de risquer ce remplacement.
 */
export async function freeProcessKey(code: string): Promise<string> {
  const [types, parcours, configs, drafts] = await Promise.all([
    listAllDossierTypes(), listParcours(), listAllWorkflowTypeConfigs(), listPendingDrafts(),
  ])
  const taken = new Set<string>([
    ...RESERVED,
    ...types.map((t) => t.workflowKey),
    ...parcours.map((p) => p.key),
    ...configs.map((c) => c.workflowKey),
    ...drafts.filter((d) => d.type === 'BPMN').map((d) => d.key),
  ])
  const base = camelFrom(code) || 'processus'
  let key = firstFree(base, taken)
  while (await getBpmnDeploymentInfo(key)) {
    taken.add(key)
    key = firstFree(base, taken)
  }
  return key
}

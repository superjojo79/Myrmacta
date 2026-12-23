import { getParcours, type ParcoursView } from '@/api/parcours'
import { toProblemDetail } from '@/api/http'
import { getDeployedBpmnXml } from '@/api/workflows'

/** Même forme que la clé d'un parcours côté serveur. */
const PARCOURS_KEY = /^[a-z][A-Za-z0-9]{0,59}$/

export interface TypeProcess {
  parcours: ParcoursView | null
  /** Le processus publié, `null` s'il n'y en a pas. */
  deployedXml: string | null
  /** Vrai quand un processus existe sans parcours : l'assistant ne le modifie pas. */
  external: boolean
}

async function parcoursOf(key: string): Promise<ParcoursView | null> {
  if (!PARCOURS_KEY.test(key)) return null
  try {
    return await getParcours(key)
  } catch (err) {
    if (toProblemDetail(err).status === 404) return null
    throw err
  }
}

/** Ce que l'assistant sait du processus d'un type, relu à chaque fois : il ne mémorise rien. */
export async function readProcess(key: string): Promise<TypeProcess> {
  const [parcours, deployedXml] = await Promise.all([parcoursOf(key), getDeployedBpmnXml(key)])
  return { parcours, deployedXml, external: !parcours && (deployedXml !== null || !PARCOURS_KEY.test(key)) }
}

/**
 * Un BPMN écrit à la main ou généré (flavor, assistant, intégrateur) peut ne porter aucune coordonnée de dessin :
 * bpmn-js refuse alors de l'afficher. La mise en page est calculée à l'affichage (registre §173).
 */
import type { ModdleElement } from 'bpmn-moddle'

const DI_NAMESPACES = {
  bpmndi: 'http://www.omg.org/spec/BPMN/20100524/DI',
  dc: 'http://www.omg.org/spec/DD/20100524/DC',
  di: 'http://www.omg.org/spec/DD/20100524/DI',
}

const HAS_DRAWING = /<(?:[\w.-]+:)?BPMNShape\b/
const HAS_PROCESS = /<(?:[\w.-]+:)?process\b/
const DRAWING = /<bpmndi:BPMNDiagram\b[\s\S]*?<\/bpmndi:BPMNDiagram>/g
const ROOT_OPENING = /<(?:[\w.-]+:)?definitions\b/
const ROOT_CLOSING = /<\/(?:[\w.-]+:)?definitions\s*>\s*$/

/** La mise en page suit les références portées par les noeuds, que les fichiers écrits à la main omettent. */
function linkFlows(container: ModdleElement) {
  for (const element of container.flowElements ?? []) {
    if (element.$type === 'bpmn:SequenceFlow') {
      const { sourceRef, targetRef } = element
      if (sourceRef && !sourceRef.outgoing?.includes(element)) (sourceRef.outgoing ??= []).push(element)
      if (targetRef && !targetRef.incoming?.includes(element)) (targetRef.incoming ??= []).push(element)
    } else if (element.flowElements) {
      linkFlows(element)
    }
  }
}

/**
 * Rend le XML tel quel s'il est déjà dessiné ou si la mise en page échoue (bpmn-js signale alors l'erreur). Sinon,
 * ajoute le dessin avant la fermeture de la racine, sans réécrire le processus.
 */
export async function ensureDiagramLayout(xml: string): Promise<string> {
  if (HAS_DRAWING.test(xml) || !HAS_PROCESS.test(xml) || !ROOT_CLOSING.test(xml)) return xml
  try {
    const [{ BpmnModdle }, { layoutProcess }] = await Promise.all([import('bpmn-moddle'), import('bpmn-auto-layout')])
    const moddle = new BpmnModdle()
    const { rootElement } = await moddle.fromXML(xml)
    for (const element of rootElement.rootElements ?? []) linkFlows(element)
    const laidOut = await layoutProcess((await moddle.toXML(rootElement)).xml)
    const drawing = laidOut.match(DRAWING)
    if (!drawing) return xml
    const namespaces = Object.entries(DI_NAMESPACES)
      .filter(([prefix]) => !xml.includes(`xmlns:${prefix}=`))
      .map(([prefix, uri]) => ` xmlns:${prefix}="${uri}"`)
      .join('')
    return xml
      .replace(ROOT_OPENING, (opening) => opening + namespaces)
      .replace(ROOT_CLOSING, (closing) => `${drawing.join('\n')}\n${closing}`)
  } catch {
    return xml
  }
}

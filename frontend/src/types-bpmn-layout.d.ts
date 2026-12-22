/** Paquets bpmn.io sans types : on ne déclare que ce que `bpmnLayout` utilise. */
declare module 'bpmn-moddle' {
  export interface ModdleElement {
    $type: string
    rootElements?: ModdleElement[]
    flowElements?: ModdleElement[]
    sourceRef?: ModdleElement
    targetRef?: ModdleElement
    incoming?: ModdleElement[]
    outgoing?: ModdleElement[]
  }
  export class BpmnModdle {
    fromXML(xml: string): Promise<{ rootElement: ModdleElement; warnings: unknown[] }>
    toXML(element: ModdleElement): Promise<{ xml: string }>
  }
}

declare module 'bpmn-auto-layout' {
  export function layoutProcess(xml: string): Promise<string>
}

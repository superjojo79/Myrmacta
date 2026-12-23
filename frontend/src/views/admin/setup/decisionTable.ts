import { getDeployedDmnXml, getDmnDraft } from '@/api/workflows'
import { DMN_13_NAMESPACE } from '@/lib/dmnXmlVersions'
import { camelFrom } from './keys'

const attribute = (value: string) =>
  value.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;')

/** Une clé ni publiée ni en brouillon : la table créée ne peut remplacer aucune autre. */
export async function freeDecisionKey(label: string): Promise<string | null> {
  const base = camelFrom(label) || 'table'
  for (let n = 1; n <= 50; n++) {
    const key = n === 1 ? base : `${base}${n}`
    const [deployed, draft] = await Promise.all([getDeployedDmnXml(key), getDmnDraft(key)])
    if (deployed === null && draft === null) return key
  }
  return null
}

export function blankDecisionTable(key: string, label: string): string {
  return `<?xml version="1.0" encoding="UTF-8"?>
<definitions xmlns="${DMN_13_NAMESPACE}" id="${key}Definitions" name="${attribute(label)}" namespace="http://myrmacta.be/decisions">
  <decision id="${key}" name="${attribute(label)}">
    <decisionTable id="${key}Table" hitPolicy="FIRST">
      <input id="Input_1">
        <inputExpression id="InputExpression_1" typeRef="string"><text></text></inputExpression>
      </input>
      <output id="Output_1" name="${key}Resultat" typeRef="string" />
    </decisionTable>
  </decision>
</definitions>`
}

/** Une table sans règle, ou dont une entrée ne lit rien, ne déciderait rien à l'exécution. */
export function isFilled(xml: string): boolean {
  const document = new DOMParser().parseFromString(xml, 'application/xml')
  const expressions = Array.from(document.getElementsByTagNameNS('*', 'inputExpression'))
  return document.getElementsByTagNameNS('*', 'rule').length > 0 && expressions.every((e) => !!e.textContent?.trim())
}

/** Vrai si le fichier contient une seule décision, celle de la clé : publier un autre identifiant remplacerait une table. */
export function holdsOnly(xml: string, key: string): boolean {
  const document = new DOMParser().parseFromString(xml, 'application/xml')
  const decisions = document.getElementsByTagNameNS('*', 'decision')
  // Un service de décision se déploie aussi comme une décision appelable : il pourrait en masquer une.
  const services = document.getElementsByTagNameNS('*', 'decisionService')
  return services.length === 0 && decisions.length === 1 && decisions[0]?.getAttribute('id') === key
}

/** La même table sous une autre clé, quand la sienne a été prise entre-temps : les règles saisies sont gardées. */
export function renamed(xml: string, from: string, to: string): string {
  return xml.replaceAll(`id="${from}"`, `id="${to}"`).replaceAll(`id="${from}Definitions"`, `id="${to}Definitions"`)
    .replaceAll(`id="${from}Table"`, `id="${to}Table"`).replaceAll(`name="${from}Resultat"`, `name="${to}Resultat"`)
}

import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { BpmnModdle } from 'bpmn-moddle'
import { describe, expect, it } from 'vitest'
import { ensureDiagramLayout } from './bpmnLayout'

const FLAVORS = [
  'notes-de-frais/bundle/bpmn/noteFrais.bpmn20.xml',
  'onboarding-collaborateur/bundle/bpmn/onboardingCollaborateur.bpmn20.xml',
]

const count = (xml: string, pattern: RegExp) => (xml.match(pattern) ?? []).length

function process(children: string, rootAttributes = '') {
  return `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" ${rootAttributes} targetNamespace="t"><process id="p">${children}</process></definitions>`
}

const LINEAR = '<startEvent id="a"/><endEvent id="b"/><sequenceFlow id="f" sourceRef="a" targetRef="b"/>'

/** Ce que bpmn-js lira : chaque forme et chaque flux dessiné, sans avertissement d'import. */
async function parse(xml: string) {
  const { warnings } = await new BpmnModdle().fromXML(xml)
  return warnings
}

describe('ensureDiagramLayout', () => {
  it.each(FLAVORS)('draws every node and flow of the public flavor %s', async (file) => {
    const source = readFileSync(resolve(__dirname, '../../../../flavors', file), 'utf8')

    const result = await ensureDiagramLayout(source)

    expect(count(result, /<bpmndi:BPMNEdge\b/g)).toBe(count(source, /<sequenceFlow\b/g))
    expect(count(result, /<bpmndi:BPMNShape\b/g)).toBeGreaterThan(0)
    expect(await parse(result)).toEqual([])
    // Le processus lui-même n'est pas réécrit : seuls les espaces de noms et le dessin sont ajoutés.
    const processOf = (xml: string) => xml.slice(xml.indexOf('<process '), xml.indexOf('</process>'))
    expect(processOf(result)).toBe(processOf(source))
  })

  it('leaves a diagram that already has coordinates untouched', async () => {
    const drawn = await ensureDiagramLayout(process(LINEAR))

    expect(await ensureDiagramLayout(drawn)).toBe(drawn)
  })

  it('handles a prefixed root and prefixed elements', async () => {
    const xml =
      '<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL" targetNamespace="t"><bpmn:process id="p"><bpmn:startEvent id="a"/><bpmn:endEvent id="b"/><bpmn:sequenceFlow id="f" sourceRef="a" targetRef="b"/></bpmn:process></bpmn:definitions>'

    const result = await ensureDiagramLayout(xml)

    expect(count(result, /<bpmndi:BPMNEdge\b/g)).toBe(1)
    expect(await parse(result)).toEqual([])
  })

  it('draws the flows inside a sub-process', async () => {
    const result = await ensureDiagramLayout(
      process(`<subProcess id="s">${LINEAR.replaceAll('id="', 'id="s_').replaceAll('Ref="', 'Ref="s_')}</subProcess>`),
    )

    expect(count(result, /<bpmndi:BPMNEdge\b/g)).toBe(1)
  })

  it.each(['', '<definitions/>', '<definitions><process id="p">', 'pas du XML'])(
    'returns unreadable or empty input as is: %s',
    async (xml) => {
      expect(await ensureDiagramLayout(xml)).toBe(xml)
    },
  )
})

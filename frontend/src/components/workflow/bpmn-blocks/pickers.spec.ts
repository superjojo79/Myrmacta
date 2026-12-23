import { beforeEach, describe, expect, it, vi } from 'vitest'
import { setBlockCatalog, setOpenProcessKey } from './blockCatalogHolder'
import { TEST_BLOCKS } from './testCatalog'
import type { ValueOption } from './types'

// Les sélecteurs chargent leurs listes dans un effet preact : ce mini-runtime exécute l'effet et garde l'état d'un
// rendu au suivant, pour voir ce que le panneau affiche avant puis après le chargement.
const hooks = vi.hoisted(() => ({
  state: [] as unknown[],
  cursor: 0,
  cleanups: [] as Array<() => void>,
  deps: [] as unknown[][],
}))
const services: Record<string, unknown> = {}
const resolve = vi.hoisted(() => vi.fn())

vi.mock('bpmn-js-properties-panel', () => ({ useService: vi.fn((name: string) => services[name]) }))
vi.mock('@bpmn-io/properties-panel', () => ({
  TextFieldEntry: vi.fn((props: object) => ({ kind: 'text', ...props })),
  TextAreaEntry: vi.fn((props: object) => ({ kind: 'area', ...props })),
  SelectEntry: vi.fn((props: object) => ({ kind: 'select', ...props })),
  CheckboxEntry: vi.fn((props: object) => ({ kind: 'checkbox', ...props })),
  ListGroup: 'ListGroup',
  isTextFieldEntryEdited: vi.fn(),
  isTextAreaEntryEdited: vi.fn(),
  isSelectEntryEdited: vi.fn(),
  isCheckboxEntryEdited: vi.fn(),
}))
vi.mock('@bpmn-io/properties-panel/preact/hooks', () => ({
  useState: (initial: unknown) => {
    const at = hooks.cursor++
    if (!(at in hooks.state)) hooks.state[at] = initial
    return [hooks.state[at], (next: unknown) => (hooks.state[at] = next)]
  },
  useEffect: (effect: () => void | (() => void), deps: unknown[]) => {
    hooks.deps.push(deps)
    const cleanup = effect()
    if (cleanup) hooks.cleanups.push(cleanup)
  },
}))
vi.mock('@/api/dossierTypes', () => ({ listAllDossierTypes: vi.fn().mockResolvedValue([]) }))
vi.mock('@/api/taskQuestionSchemas', () => ({
  listTaskQuestionSchemas: vi.fn().mockResolvedValue({
    content: [{ schemaKey: 'avis', fieldDefinitions: [{ name: 'decision' }, { name: 'commentaire' }] }],
    totalPages: 1,
    totalElements: 1,
  }),
}))
vi.mock('./valueSourceResolver', () => ({
  resolveValueSourceCached: resolve,
  resetValueSourceCache: vi.fn(),
  peekValueSource: vi.fn(),
}))

const { default: BlockPropertiesProvider } = await import('./blockPropertiesProvider')
const { default: FlowablePropertiesProvider } = await import('../bpmn-properties/flowablePropertiesProvider')

interface Entry {
  kind: string
  id: string
  label: string
  description?: string
  getValue: () => string
  setValue: (value: string) => void
  getOptions: () => ValueOption[]
  disabled?: boolean
}
type Component = (props: { element: unknown }) => Entry | null
interface Group {
  id: string
  label: string
  shouldOpen: boolean
  entries?: Array<{ id: string; component: Component }>
  items?: Array<{ entries: Array<{ id: string; component: Component }> }>
}
type Provider = { getGroups: (e: unknown) => (g: unknown[]) => Group[] }

const modeling = { updateModdleProperties: vi.fn() }
const written = vi.fn()

function element(type: string, attrs: Record<string, unknown> = {}, signers: object[] = []) {
  const values = signers.map((s) => ({ $type: 'flowable:signer', ...s }))
  return {
    id: 'Task_1',
    type,
    businessObject: {
      $type: type,
      $instanceOf: (t: string) => t === type,
      get: (key: string) => (key === 'extensionElements' ? { get: () => values, set: written } : attrs[key]),
    },
  }
}

function groups(Ctor: unknown, el: unknown): Group[] {
  const panel = { registerProvider: vi.fn() }
  const injector = { get: (name: string) => services[name] }
  new (Ctor as new (p: unknown, i: unknown) => void)(panel, injector)
  return (panel.registerProvider.mock.calls[0][1] as Provider).getGroups(el)([{ id: 'general' }])
}

function component(Ctor: unknown, el: unknown, id: string): Component {
  const entries = groups(Ctor, el).flatMap((g) => [...(g.entries ?? []), ...(g.items ?? []).flatMap((i) => i.entries)])
  return entries.find((e) => e.id === id)!.component
}

/** Premier rendu, fin du chargement, second rendu. */
async function render(entry: Component, el: unknown) {
  hooks.state = []
  hooks.cursor = 0
  const before = entry({ element: el })
  await Promise.resolve()
  await Promise.resolve()
  hooks.cursor = 0
  return { before, after: entry({ element: el }) }
}

const options = [
  { value: 'A', label: 'Alpha' },
  { value: 'B', label: 'Beta' },
]

beforeEach(() => {
  vi.clearAllMocks()
  hooks.state = []
  hooks.cursor = 0
  hooks.cleanups = []
  hooks.deps = []
  resolve.mockResolvedValue(options)
  setBlockCatalog(TEST_BLOCKS)
  setOpenProcessKey('credit')
  services.modeling = modeling
  services.moddle = { createAny: vi.fn((name: string, _ns: string, props: object) => ({ $type: name, ...props })) }
  services.bpmnFactory = { create: vi.fn(() => ({ values: [], get: () => [], set: vi.fn() })) }
  services.debounceInput = (fn: unknown) => fn
  services.elementRegistry = { getAll: () => [] }
})

describe.each([
  ['flowable:candidateGroups', 'userGroups', 'Groupe qui traite la tâche', 'bpmn:UserTask'],
  ['flowable:formKey', 'formKeys', 'Formulaire de la tâche', 'bpmn:UserTask'],
])('%s choisi dans une liste (§181)', (attribute, source, label, type) => {
  it('liste désactivée pendant le chargement, puis la liste ; lit, écrit et retire l’attribut', async () => {
    const el = element(type, { [attribute]: 'A' })
    const { before, after } = await render(component(FlowablePropertiesProvider, el, attribute), el)

    expect(resolve).toHaveBeenCalledWith(source, { processKey: 'credit' })
    expect(hooks.deps[0]).toEqual(['Task_1'])
    // Jamais un champ de saisie pendant le chargement : la frappe serait perdue à l'arrivée de la liste.
    expect(before).toMatchObject({ kind: 'select', id: attribute, label, disabled: true })
    expect(before!.getValue()).toBe('A')
    expect(before!.getOptions()).toEqual([{ value: 'A', label: 'A (chargement…)' }])
    expect(after).toMatchObject({ kind: 'select', id: attribute, label })
    expect(after!.getValue()).toBe('A')
    expect(after!.getOptions()).toEqual([{ value: '', label: '— non renseigné —' }, ...options])

    after!.setValue('B')
    expect(modeling.updateModdleProperties).toHaveBeenLastCalledWith(el, el.businessObject, { [attribute]: 'B' })
    after!.setValue('')
    expect(modeling.updateModdleProperties).toHaveBeenLastCalledWith(el, el.businessObject, { [attribute]: undefined })
  })

  it('garde visible une valeur inconnue, et reste en saisie libre sans liste', async () => {
    const el = element(type, { [attribute]: 'Z' })
    const entry = component(FlowablePropertiesProvider, el, attribute)
    expect((await render(entry, el)).after!.getOptions()[1]).toEqual({ value: 'Z', label: 'Z (introuvable)' })

    for (const none of [null, []]) {
      resolve.mockResolvedValue(none)
      expect((await render(entry, el)).after).toMatchObject({ kind: 'text' })
    }
  })

  it('ignore une réponse arrivée après la fermeture du panneau', async () => {
    const el = element(type)
    const entry = component(FlowablePropertiesProvider, el, attribute)
    hooks.state = []
    hooks.cursor = 0
    entry({ element: el })
    hooks.cleanups.forEach((cleanup) => cleanup())
    await Promise.resolve()
    await Promise.resolve()
    expect(hooks.state[0]).toBeUndefined()
  })
})

describe('table de décision de la section avancée (§181)', () => {
  it('se choisit dans la liste des tables déployées', async () => {
    const el = element('bpmn:ServiceTask')
    const entry = component(FlowablePropertiesProvider, el, 'flowable:decisionTableReferenceKey')
    const { before, after } = await render(entry, el)
    expect(resolve).toHaveBeenCalledWith('dmnTables', { processKey: 'credit' })
    expect(before).toMatchObject({ kind: 'select', label: 'Clé de la table de décision', disabled: true })
    expect(before!.getOptions()).toEqual([{ value: '', label: 'Chargement…' }])
    expect(after).toMatchObject({ kind: 'select', id: 'flowable:decisionTableReferenceKey', label: 'Clé de la table de décision' })
    expect(after!.getValue()).toBe('')
    after!.setValue('A')
    expect(modeling.updateModdleProperties).toHaveBeenCalledWith(el, el.businessObject, expect.anything())
  })
})

describe('qui traite (§181)', () => {
  it('a son propre groupe, ouvert', () => {
    const found = groups(FlowablePropertiesProvider, element('bpmn:UserTask')).find((g) => g.id === 'flowable-assignment')!
    expect(found).toMatchObject({ label: 'Qui traite', shouldOpen: true })
    expect(groups(FlowablePropertiesProvider, element('bpmn:ServiceTask')).some((g) => g.id === 'flowable-assignment')).toBe(false)
  })
})

describe('champ du dossier comme source (§181)', () => {
  const signing = () =>
    element(
      'bpmn:ServiceTask',
      { 'flowable:delegateExpression': '${signatureRequestTask}', 'flowable:signatureDocument': 'A' },
      [
        { source: 'B', kind: 'EXTERNAL', required: 'true', name: 'Client' },
        { source: 'variable:autre', kind: 'EXTERNAL', required: 'true', name: 'Autre' },
      ],
    )

  it('propose les champs connus et reflète la valeur du bloc', async () => {
    const el = signing()
    const { before, after } = await render(component(BlockPropertiesProvider, el, 'block-signatureDocument-field'), el)
    expect(before).toBeNull()
    expect(resolve).toHaveBeenCalledWith('dossierFields', { processKey: 'credit' })
    expect(hooks.deps[0]).toEqual(['Task_1'])
    expect(after).toMatchObject({ kind: 'select', id: 'block-signatureDocument-field', label: 'Champ du dossier' })
    expect(after!.getValue()).toBe('A')
    expect(after!.getOptions()).toEqual([{ value: '', label: '— choisir un champ —' }, ...options])
  })

  it('écrit la source du signataire choisi, sans toucher aux autres', async () => {
    const el = signing()
    const { after } = await render(component(BlockPropertiesProvider, el, 'block-signer-0-field'), el)
    expect(after!.getValue()).toBe('B')
    after!.setValue('A')
    expect(written).toHaveBeenCalledWith('values', [
      expect.objectContaining({ source: 'A', name: 'Client' }),
      expect.objectContaining({ source: 'variable:autre', name: 'Autre' }),
    ])
    expect((await render(component(BlockPropertiesProvider, el, 'block-signer-1-field'), el)).after!.getValue()).toBe('')
  })

  it('ignore une réponse arrivée après la fermeture du panneau', async () => {
    const el = signing()
    const entry = component(BlockPropertiesProvider, el, 'block-signatureDocument-field')
    entry({ element: el })
    hooks.cleanups.forEach((cleanup) => cleanup())
    await Promise.resolve()
    await Promise.resolve()
    expect(hooks.state[0]).toBeUndefined()
  })
})

describe('entrées du panneau « Brique » : listes, bornes et signataires', () => {
  const task = (bean: string, attrs: Record<string, unknown> = {}, signers: object[] = [], type = 'bpmn:ServiceTask') =>
    element(type, { 'flowable:delegateExpression': `\${${bean}}`, ...attrs }, signers)
  const entryOf = (el: unknown, id: string) => component(BlockPropertiesProvider, el, id)
  const lastWrite = () => modeling.updateModdleProperties.mock.calls.at(-1)![2]

  it('une référence : saisie libre et explication sans liste, liste avec la valeur inconnue sinon', async () => {
    const el = task('documentGenerationTask', { 'flowable:documentType': 'Z' })
    const { before, after } = await render(entryOf(el, 'block-documentType'), el)
    expect(before).toMatchObject({ kind: 'select', id: 'block-documentType', label: 'documentType', disabled: true })
    expect(before!.description).not.toContain('Liste indisponible')
    expect(before!.getOptions()).toEqual([{ value: 'Z', label: 'Z (chargement…)' }])
    expect(before!.getValue()).toBe('Z')
    expect(resolve).toHaveBeenCalledWith('documentTemplates', { processKey: 'credit', instanceId: '' })
    expect(hooks.deps[0]).toEqual(['Task_1', ''])
    expect(after).toMatchObject({ kind: 'select', id: 'block-documentType' })
    expect(after!.getValue()).toBe('Z')
    expect(after!.getOptions()).toEqual([
      { value: '', label: '— non renseigné —' },
      { value: 'Z', label: 'Z (introuvable)' },
      ...options,
    ])
  })

  it('une référence connue ou vide n’ajoute rien à la liste', async () => {
    for (const value of ['A', '']) {
      const el = task('documentGenerationTask', { 'flowable:documentType': value })
      const { after } = await render(entryOf(el, 'block-documentType'), el)
      expect(after!.getOptions()).toEqual([{ value: '', label: '— non renseigné —' }, ...options])
    }
  })

  it('une référence sans liste reste en saisie libre et le dit', async () => {
    resolve.mockResolvedValue(null)
    const el = task('documentGenerationTask', { 'flowable:documentType': 'Z' })
    const { after } = await render(entryOf(el, 'block-documentType'), el)
    expect(after).toMatchObject({ kind: 'text', id: 'block-documentType' })
    expect(after!.description).toContain('Liste indisponible : saisie libre, existence vérifiée au déploiement.')
  })

  it('les statuts et les opérations expliquent pourquoi la saisie est libre', async () => {
    resolve.mockResolvedValue(null)
    const status = task('updateWorkflowLinkStatusTask')
    expect((await render(entryOf(status, 'block-targetWorkflowStatus'), status)).after!.description)
      .toContain('Aucune configuration de workflow pour ce process')
    const connector = task('connectorServiceTask', { 'flowable:connectorInstanceId': ' abc ' })
    const { after } = await render(entryOf(connector, 'block-connectorOperation'), connector)
    expect(after!.description).toContain('Choisissez d’abord un connecteur qui a un contrat')
    expect(resolve).toHaveBeenLastCalledWith('connectorOperations', { processKey: 'credit', instanceId: 'abc' })
  })

  it('les bornes d’un entier et la longueur d’un texte sont contrôlées à la saisie', () => {
    const el = task('signatureRequestTask')
    const check = (value: string) =>
      (entryOf(el, 'block-signatureDeadlineDays')({ element: el }) as unknown as { validate: (v: string) => string | undefined })
        .validate(value)
    for (const ok of ['1', '365']) expect(check(ok)).toBeUndefined()
    for (const wrong of ['0', '366', '1.5']) expect(check(wrong)).toBe('Entier entre 1 et 365 attendu.')
    const variant = task('documentGenerationTask')
    const text = entryOf(variant, 'block-documentVariant')({ element: variant }) as unknown as {
      validate: (v: string) => string | undefined
      getValue: () => string
    }
    expect(text.getValue()).toBe('')
    expect(text.validate('x'.repeat(201))).toMatch(/caractères au plus\.$/)
  })

  it('un choix multiple coche et décoche', () => {
    const el = task('notificationDispatchTask', { 'flowable:notificationChannels': 'EMAIL' })
    const box = (option: string) =>
      entryOf(el, `block-notificationChannels-${option}`)({ element: el }) as unknown as {
        label: string
        getValue: () => boolean
        setValue: (v: boolean) => void
      }
    expect(box('EMAIL').label).toBe('notificationChannels : EMAIL')
    expect(box('EMAIL').getValue()).toBe(true)
    expect(box('WEBHOOK').getValue()).toBe(false)
    box('WEBHOOK').setValue(true)
    expect(lastWrite()).toEqual({ 'flowable:notificationChannels': 'EMAIL,WEBHOOK' })
    box('EMAIL').setValue(false)
    expect(lastWrite()).toEqual({ 'flowable:notificationChannels': undefined })
  })

  it('les signataires se lisent, se modifient, s’ajoutent et se retirent', () => {
    const el = task('signatureRequestTask', {}, [
      { source: 'variable:a', kind: 'INTERNAL', required: 'false', name: 'Alice' },
      { source: 'variable:b', kind: 'EXTERNAL', required: 'true' },
      { source: '', kind: 'EXTERNAL', required: 'true' },
    ])
    const group = groups(BlockPropertiesProvider, el).find((g) => g.id === 'block-signers') as unknown as {
      label: string
      shouldOpen: boolean
      add: () => void
      items: Array<{ id: string; label: string; remove: () => void; entries: Array<{ id: string; component: Component; isEdited: unknown }> }>
    }
    expect(group).toMatchObject({ label: 'Signataires', shouldOpen: true })
    expect(group.items.map((i) => i.label)).toEqual(['Alice', 'variable:b', 'Signataire 3'])
    expect(group.items[0].id).toBe('block-signer-0')
    const field = (name: string) =>
      group.items[0].entries.find((e) => e.id === `block-signer-0-${name}`)!.component({ element: el }) as unknown as {
        kind: string
        label: string
        getValue: () => unknown
        setValue: (v: unknown) => void
        getOptions: () => ValueOption[]
      }
    const first = () => (written.mock.calls.at(-1)![1] as Array<Record<string, unknown>>)[0]

    expect(field('source')).toMatchObject({ kind: 'text', label: 'Source (dossierField:<champ> ou variable:<nom>)' })
    expect(field('name')).toMatchObject({ kind: 'text', label: 'Nom affiché (facultatif)' })
    expect(field('kind')).toMatchObject({ kind: 'select', label: 'Type' })
    expect(field('required')).toMatchObject({ kind: 'checkbox', label: 'Obligatoire' })
    expect(field('source').getValue()).toBe('variable:a')
    expect(field('kind').getValue()).toBe('INTERNAL')
    expect(field('required').getValue()).toBe(false)
    expect(field('kind').getOptions()).toEqual([
      { value: 'EXTERNAL', label: 'Externe (portail)' },
      { value: 'INTERNAL', label: 'Interne (utilisateur)' },
    ])
    field('source').setValue('variable:z')
    expect(first()).toMatchObject({ source: 'variable:z' })
    field('source').setValue(undefined)
    expect(first()).toMatchObject({ source: '' })
    field('kind').setValue('EXTERNAL')
    expect(first()).toMatchObject({ kind: 'EXTERNAL' })
    field('required').setValue(true)
    expect(first()).toMatchObject({ required: 'true' })

    group.add()
    expect(written.mock.calls.at(-1)![1]).toHaveLength(4)
    expect((written.mock.calls.at(-1)![1] as unknown[])[3]).toMatchObject({ source: '', kind: 'EXTERNAL', required: 'true' })
    group.items[1].remove()
    expect((written.mock.calls.at(-1)![1] as Array<{ source: string }>).map((s) => s.source)).toEqual(['variable:a', ''])
  })
})

describe('table de décision : lecture et écriture de flowable:field', () => {
  interface Node {
    $type: string
    name?: string
    $body?: string
    $children?: Node[]
  }
  function dmnTask(initial: Node[] | null) {
    let values = initial
    const container = { get: () => values ?? [], set: (_: string, next: Node[]) => (values = next) }
    let present = initial !== null
    const el = {
      id: 'Task_1',
      type: 'bpmn:ServiceTask',
      businessObject: {
        $type: 'bpmn:ServiceTask',
        $instanceOf: (t: string) => t === 'bpmn:ServiceTask',
        get: (key: string) => (key === 'extensionElements' && present ? container : undefined),
      },
    }
    services.bpmnFactory = {
      create: vi.fn(() => {
        present = true
        values = []
        return container
      }),
    }
    return { el, values: () => values ?? [] }
  }
  const field = (name: string, body: string): Node => ({
    $type: 'flowable:field',
    name,
    $children: [{ $type: 'flowable:string', $body: body }],
  })
  const read = async (el: unknown) =>
    (await render(component(FlowablePropertiesProvider, el, 'flowable:decisionTableReferenceKey'), el)).after!

  it('lit le champ de la table, pas un autre champ', async () => {
    const { el } = dmnTask([field('autre', 'x'), { $type: 'flowable:other' }, field('decisionTableReferenceKey', 'A')])
    expect((await read(el)).getValue()).toBe('A')
    expect((await read(dmnTask([field('autre', 'x')]).el)).getValue()).toBe('')
    expect((await read(dmnTask(null).el)).getValue()).toBe('')
  })

  it('remplace le champ, garde les autres, et le retire quand on vide', async () => {
    const task = dmnTask([field('autre', 'x'), field('decisionTableReferenceKey', 'A')])
    const entry = await read(task.el)
    entry.setValue('B')
    expect(task.values()).toEqual([
      field('autre', 'x'),
      expect.objectContaining({
        $type: 'flowable:field',
        name: 'decisionTableReferenceKey',
        $children: [expect.objectContaining({ $type: 'flowable:string', $body: 'B' })],
      }),
    ])
    expect(modeling.updateModdleProperties).toHaveBeenLastCalledWith(task.el, task.el.businessObject, {
      extensionElements: expect.anything(),
    })
    entry.setValue('')
    expect(task.values()).toEqual([field('autre', 'x')])
  })

  it('crée les extensions quand la tâche n’en a pas', async () => {
    const task = dmnTask(null)
    ;(await read(task.el)).setValue('A')
    expect((services.bpmnFactory as { create: ReturnType<typeof vi.fn> }).create)
      .toHaveBeenCalledWith('bpmn:ExtensionElements', { values: [] })
    expect(task.values()).toHaveLength(1)
  })
})

describe('insérer une variable', () => {
  type Node = { type: string; props: Record<string, unknown> & { children?: unknown } }
  const all = (node: unknown): Node[] => {
    if (Array.isArray(node)) return node.flatMap(all)
    if (!node || typeof node !== 'object') return []
    return [node as Node, ...all((node as Node).props.children)]
  }
  const select = (node: unknown) => all(node).find((n) => n.type === 'select')!
  const choose = (node: unknown, label: string) => {
    const option = all(node).find((n) => n.type === 'option' && [n.props.children].flat().join('') === label)!
    const target = { value: option.props.value as string }
    ;(select(node).props.onChange as (e: unknown) => void)({ target })
    return target
  }
  const user = () => ({
    businessObject: { $type: 'bpmn:UserTask', get: (k: string) => (k === 'flowable:formKey' ? 'user-question:avis' : undefined) },
  })

  beforeEach(() => {
    services.elementRegistry = { getAll: () => [user()] }
  })

  async function insertFor(el: unknown, id: string) {
    const entry = component(BlockPropertiesProvider, el, id) as unknown as (props: { element: unknown }) => unknown
    hooks.state = []
    hooks.cursor = 0
    expect(entry({ element: el })).toBeNull()
    await vi.waitFor(() => expect(hooks.state[0]).toBeDefined())
    hooks.cursor = 0
    return entry({ element: el })
  }

  it('écrit la variable choisie dans le paramètre, et le menu revient à son invite', async () => {
    const el = element('bpmn:ServiceTask', { 'flowable:delegateExpression': '${notificationDispatchTask}' })
    const node = await insertFor(el, 'block-notificationTo-insert')
    expect(select(node).props['aria-label']).toBe('Insérer une variable')
    const target = choose(node, 'decision')
    expect(target.value).toBe('')
    expect(modeling.updateModdleProperties).toHaveBeenLastCalledWith(el, el.businessObject, {
      'flowable:notificationTo': 'variable:decision',
    })
  })

  it('insère au curseur de ce qui est tapé dans le champ, même pas encore enregistré', async () => {
    const base = TEST_BLOCKS[0]
    setBlockCatalog([
      {
        ...base,
        id: 'evaluate-expression',
        marker: { ...base.marker, delegate: 'businessExpressionTask' },
        parameters: [{ ...base.parameters[1], name: 'formula' }],
      },
    ])
    const field = document.createElement('input')
    field.id = 'bio-properties-panel-block-formula'
    field.value = 'a + '
    document.body.append(field)
    field.setSelectionRange(4, 4)
    const el = element('bpmn:ServiceTask', { 'flowable:delegateExpression': '${businessExpressionTask}' })
    choose(await insertFor(el, 'block-formula-insert'), 'decision')
    expect(modeling.updateModdleProperties).toHaveBeenLastCalledWith(el, el.businessObject, {
      'flowable:formula': 'a + variables.decision',
    })
    field.remove()
  })

  it('propose la source d’un signataire et ignore l’invite', async () => {
    const el = element('bpmn:ServiceTask', { 'flowable:delegateExpression': '${signatureRequestTask}' }, [
      { source: '', kind: 'EXTERNAL', required: 'true', name: '' },
    ])
    const node = await insertFor(el, 'block-signer-0-source-insert')
    ;(select(node).props.onChange as (e: unknown) => void)({ target: { value: '' } })
    expect(written).not.toHaveBeenCalled()
    choose(node, 'commentaire')
    expect(written).toHaveBeenCalled()
  })

  it('pas de menu quand il n’y a rien à proposer', async () => {
    services.elementRegistry = { getAll: () => [] }
    const el = element('bpmn:ServiceTask', { 'flowable:delegateExpression': '${notificationDispatchTask}' })
    expect(await insertFor(el, 'block-notificationTo-insert')).toBeNull()
  })

  it('dit qu’un message est envoyé tel quel et n’y propose rien', () => {
    const el = element('bpmn:ServiceTask', { 'flowable:delegateExpression': '${notificationDispatchTask}' })
    const ids = groups(BlockPropertiesProvider, el).flatMap((g) => g.entries ?? []).map((e) => e.id)
    expect(ids).not.toContain('block-notificationBody-insert')
  })
})

// E2E « pilotage » — §187 : assistant de mise en service, d'un type qui n'existe pas à un type actif.
import { expect, test } from '@playwright/test'
import { mockSession, openApp } from './support/pilotage'

const json = (body: unknown, status = 200) => ({ status, contentType: 'application/json', body: JSON.stringify(body) })

test('E2E-SETUP-1 a dossier type goes from nothing to live without another screen', async ({ page }) => {
  await mockSession(page)
  const written: string[] = []
  let type: Record<string, unknown> | null = null
  let access: unknown[] = []
  let parcours: Record<string, unknown> | null = null
  let deployed = false
  const emptyPage = { content: [], page: 0, size: 100, totalElements: 0, totalPages: 0 }
  const group = { code: 'RH', label: 'RH', idpGroup: null, members: [], responsibles: [] }
  const xml = '<?xml version="1.0"?><definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"><process id="conge"/></definitions>'

  await page.route(/\/api\/(dossier-types|document-templates|notification-templates|parcours|user-groups|workflow-bpmn-deployments|admin\/drafts|task-question-schemas|workflow-type-configs)/, async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const method = request.method()
    if (method !== 'GET') written.push(`${method} ${path}`)
    if (path === '/api/document-templates' || path === '/api/notification-templates') return route.fulfill(json(emptyPage))
    if (path === '/api/dossier-types' && method === 'POST') {
      type = { id: 't9', tenantId: 't', fieldDefinitions: [], ...request.postDataJSON() }
      return route.fulfill(json(type, 201))
    }
    if (path === '/api/dossier-types') return route.fulfill(json({ ...emptyPage, content: type ? [type] : [] }))
    if (path === '/api/dossier-types/CONGE/group-acl' && method === 'GET') return route.fulfill(json(access))
    if (path === '/api/dossier-types/CONGE/group-acl') {
      access = [request.postDataJSON()]
      return route.fulfill({ status: 204 })
    }
    if (path === '/api/dossier-types/CONGE/readiness') {
      return route.fulfill(json({ dossierTypeCode: 'CONGE', workflowKey: 'conge', ready: true, findings: [] }))
    }
    if (path === '/api/dossier-types/CONGE') {
      type = { ...type, ...request.postDataJSON() }
      return route.fulfill(json(type))
    }
    if (path === '/api/user-groups/directory') return route.fulfill(json([]))
    if (path === '/api/user-groups') return route.fulfill(json([group]))
    if (path === '/api/workflow-bpmn-deployments/info') return route.fulfill({ status: 204 })
    if (path === '/api/workflow-bpmn-deployments/conge/xml') {
      return deployed ? route.fulfill({ status: 200, contentType: 'text/xml', body: xml }) : route.fulfill({ status: 204 })
    }
    if (path === '/api/parcours/preview' || path === '/api/parcours/conge/compile') {
      return route.fulfill(json({ xml, sha256: 'a'.repeat(64), warnings: [], draftWritten: true, replacedExistingDraft: false, draftUpdatedAt: '2026-12-23T10:00:00Z' }))
    }
    if (path === '/api/parcours/conge' && method === 'PUT') {
      parcours = { key: 'conge', version: 1, updatedAt: 't', updatedBy: 'u', ...request.postDataJSON() }
      return route.fulfill(json(parcours))
    }
    if (path === '/api/parcours/conge') return parcours ? route.fulfill(json(parcours)) : route.fulfill(json({ status: 404 }, 404))
    if (path === '/api/parcours') return route.fulfill(json([]))
    if (path === '/api/admin/drafts/BPMN/conge/publish') {
      deployed = true
      return route.fulfill(json({ id: 'p1', artifactKey: 'conge' }))
    }
    if (path === '/api/admin/drafts') return route.fulfill(json([]))
    if (path === '/api/task-question-schemas' || path === '/api/workflow-type-configs') return route.fulfill(json(emptyPage))
    return route.fallback()
  })

  await openApp(page)
  await page.getByRole('link', { name: 'Mise en service' }).click()
  await page.getByTestId('setup-label').fill('Congé')
  await page.getByTestId('setup-next').click()

  await page.getByTestId('setup-existing-group').selectOption('RH')
  await page.getByTestId('setup-existing-add').click()
  await page.getByTestId('setup-next').click()

  // Connexions, documents et notifications sont facultatifs.
  await page.getByTestId('setup-next').click()
  await page.getByTestId('setup-next').click()
  await page.getByTestId('setup-next').click()

  await page.getByTestId('step-add').click()
  await page.getByTestId('setup-next').click()

  // Le suivi aussi.
  await page.getByTestId('setup-next').click()

  await page.getByTestId('setup-go').click()
  await expect(page.getByTestId('setup-done')).toBeVisible()
  await expect(page.getByTestId('setup-try')).toHaveAttribute('href', /\/dossiers\/new\?type=CONGE/)
  expect(written).toContain('POST /api/admin/drafts/BPMN/conge/publish')
  expect(written.indexOf('PATCH /api/dossier-types/CONGE')).toBeGreaterThan(written.indexOf('POST /api/admin/drafts/BPMN/conge/publish'))

  // Le dossier d'essai est ouvert et son workflow démarré sans autre geste.
  const dossier = { id: 'd9', tenantId: 't', reference: 'DOS-9', dossierTypeCode: 'CONGE', label: 'Essai', status: 'DRAFT', fields: {}, version: 0, canEdit: true }
  const trial: string[] = []
  await page.route(/\/api\/dossiers(\/d9\/(status|workflows))?$/, async (route) => {
    const request = route.request()
    if (request.method() === 'GET') return route.fallback()
    trial.push(`${request.method()} ${new URL(request.url()).pathname}`)
    return route.fulfill(json(dossier, request.method() === 'POST' ? 201 : 200))
  })
  await page.getByTestId('setup-try').click()
  await expect(page.getByTestId('trial-hint')).toBeVisible()
  await page.locator('#dossier-label').fill('Essai')
  await page.getByRole('button', { name: 'Créer' }).click()
  await expect.poll(() => trial).toEqual(['POST /api/dossiers', 'PATCH /api/dossiers/d9/status', 'POST /api/dossiers/d9/workflows'])
})

test('E2E-SETUP-2 a connection and a decision table are created from the steps', async ({ page }) => {
  await mockSession(page)
  const type = { id: 't9', tenantId: 't', code: 'CONGE', label: 'Congé', workflowKey: 'conge', active: false, fieldDefinitions: [] }
  const emptyPage = { content: [], page: 0, size: 100, totalElements: 0, totalPages: 0 }
  let published = ''
  let draftXml = ''

  await page.route(/\/api\/(dossier-types|document-templates|notification-templates|parcours|user-groups|workflow-bpmn-deployments|admin\/drafts|task-question-schemas|connectors|connector-definitions|dmn-decision-)/, async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const method = request.method()
    if (path === '/api/dossier-types') return route.fulfill(json({ ...emptyPage, content: [type] }))
    if (path === '/api/dossier-types/CONGE/group-acl') return route.fulfill(json([]))
    if (path === '/api/connector-definitions') {
      return route.fulfill(json({ ...emptyPage, totalPages: 1, content: [{ type: 'http-rest', label: 'HTTP', configSchema: [
        { name: 'authHeaderValue', label: 'Secret', type: 'PASSWORD', required: false },
      ] }] }))
    }
    if (path === '/api/connectors' && method === 'POST') return route.fulfill(json({ id: 'c2', name: 'ERP', ...request.postDataJSON() }, 201))
    if (path.startsWith('/api/dmn-decision-drafts/')) {
      if (method === 'PUT') {
        draftXml = request.postDataJSON().xml
        return route.fulfill(json({ decisionKey: 'bareme', xml: draftXml, updatedAt: '2026-12-23T10:00:00Z', updatedBy: 'u' }))
      }
      return route.fulfill({ status: 204 })
    }
    if (path.startsWith('/api/dmn-decision-deployments')) return route.fulfill({ status: 204 })
    if (path === '/api/admin/drafts/DMN/bareme/publish') {
      published = 'bareme'
      return route.fulfill(json({ id: 'p1', artifactKey: 'bareme' }))
    }
    if (path === '/api/workflow-bpmn-deployments/conge/xml') return route.fulfill({ status: 204 })
    if (path === '/api/parcours/conge') return route.fulfill(json({ status: 404 }, 404))
    if (path === '/api/user-groups') return route.fulfill(json([]))
    if (path === '/api/task-question-schemas') {
      return route.fulfill(json({ ...emptyPage, totalPages: 1, content: [{ id: 's1', schemaKey: 'demande', label: 'Demande',
        fieldDefinitions: [{ name: 'montant', label: 'Montant', type: 'NUMBER', required: true }] }] }))
    }
    return route.fulfill(json(emptyPage))
  })

  await openApp(page)
  await page.goto('/admin/setup/CONGE')
  await page.getByTestId('setup-tab-steps').click()

  await page.getByText('Créer une connexion', { exact: true }).click()
  await page.getByTestId('setup-connection-name').fill('ERP')
  await page.getByTestId('connector-config-field-authHeaderValue').fill('s3cr3t')
  await page.getByTestId('setup-connection-create').click()
  await expect(page.getByText('Connexion « ERP » créée.')).toBeVisible()
  await expect(page.getByTestId('connector-config-field-authHeaderValue')).toHaveValue('')

  await page.getByText('Créer une table de décision', { exact: true }).click()
  await page.getByTestId('setup-decision-label').fill('Barème')
  await page.getByTestId('setup-decision-start').click()
  // La table s'ouvre dans le vrai éditeur, et le fichier produit ne porte que la clé générée.
  await expect(page.getByTestId('setup-decisions').locator('.tjs-table, .dmn-decision-table-container').first()).toBeVisible()
  await page.getByTestId('setup-decision-publish').click()
  await expect(page.getByText('ajoutez au moins une règle')).toBeVisible()
  await page.getByTestId('setup-decision-input').selectOption({ label: 'Montant (montant)' })
  await page.locator('tfoot.add-rule').click()
  await page.getByTestId('setup-decision-publish').click()
  await expect(page.getByText('Table « bareme » publiée.')).toBeVisible()
  expect(published).toBe('bareme')
  expect(draftXml).toContain('id="bareme"')
})

test('E2E-SETUP-3 unsaved steps survive a tab change and an inbound connection knows its process', async ({ page }) => {
  await mockSession(page)
  const type = { id: 't9', tenantId: 't', code: 'CONGE', label: 'Congé', workflowKey: 'conge', active: false, fieldDefinitions: [] }
  const emptyPage = { content: [], page: 0, size: 100, totalElements: 0, totalPages: 0 }
  const inbound = { type: 'imap', label: 'IMAP', capabilities: [], configSchema: ['processKey', 'dossierTypeCode'].map((name) => ({ name, label: name, type: 'STRING', required: true })) }

  await page.route(/\/api\/(dossier-types|document-templates|notification-templates|parcours|user-groups|workflow-bpmn-deployments|admin\/drafts|task-question-schemas|connectors|connector-definitions)/, async (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/dossier-types') return route.fulfill(json({ ...emptyPage, content: [type] }))
    if (path === '/api/dossier-types/CONGE/group-acl') return route.fulfill(json([]))
    if (path === '/api/connector-definitions') return route.fulfill(json({ ...emptyPage, totalPages: 1, content: [inbound] }))
    if (path === '/api/connectors') return route.fulfill(json(emptyPage))
    if (path === '/api/parcours/conge') return route.fulfill(json({ status: 404 }, 404))
    if (path === '/api/parcours' || path === '/api/admin/drafts') return route.fulfill(json([]))
    if (path === '/api/workflow-bpmn-deployments/conge/xml' || path === '/api/workflow-bpmn-deployments/info') return route.fulfill({ status: 204 })
    if (path === '/api/task-question-schemas') return route.fulfill(json(emptyPage))
    return route.fallback()
  })

  await openApp(page)
  await page.getByRole('link', { name: 'Mise en service' }).click()
  await page.getByRole('link', { name: 'Congé (CONGE)' }).click()
  await page.getByTestId('setup-tab-connections').click()
  await expect(page.getByTestId('connector-config-field-processKey')).toHaveValue('conge')
  await expect(page.getByTestId('connector-config-field-dossierTypeCode')).toHaveValue('CONGE')

  await page.getByTestId('setup-tab-steps').click()
  await page.getByTestId('step-add').click()
  await page.getByTestId('setup-tab-launch').click()
  await expect(page.getByTestId('setup-unsaved')).toBeVisible()
  await page.getByTestId('setup-tab-steps').click()
  await expect(page.getByTestId('step-remove')).toHaveCount(1)
})

test('E2E-SETUP-4 a template citing an unknown field warns but does not block the activation', async ({ page }) => {
  await mockSession(page)
  const type = { id: 't9', tenantId: 't', code: 'CONGE', label: 'Congé', workflowKey: 'conge', active: false, fieldDefinitions: [] }
  const emptyPage = { content: [], page: 0, size: 100, totalElements: 0, totalPages: 0 }
  const xml = '<?xml version="1.0"?><definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"><process id="conge"/></definitions>'
  const parcours = {
    key: 'conge', label: 'Congé', version: 1, updatedAt: 't', updatedBy: 'u',
    definition: { statuses: [], allowedDossierStatuses: ['OUVERT'], onStartDossierStatus: null, dossierTypeCode: 'CONGE', steps: [] },
  }
  let activated: unknown = null

  await page.route(/\/api\/(dossier-types|document-templates|notification-templates|parcours|user-groups|workflow-bpmn-deployments|admin\/drafts|task-question-schemas|workflow-type-configs)/, async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const method = request.method()
    if (path === '/api/dossier-types') return route.fulfill(json({ ...emptyPage, content: [type] }))
    if (path === '/api/dossier-types/CONGE/group-acl') return route.fulfill(json([]))
    if (path === '/api/dossier-types/CONGE/readiness') {
      // Avant activation le bilan voit le type inactif ; après, il ne voit plus que l'avertissement.
      const inactive = activated === null ? [
        { check: 'TYPE_INACTIVE', severity: 'BLOCKER', stepId: null, stepName: null, value: 'CONGE', source: null },
      ] : []
      return route.fulfill(json({
        dossierTypeCode: 'CONGE', workflowKey: 'conge', ready: false,
        findings: [
          ...inactive,
          { check: 'TEMPLATE_UNKNOWN_FIELD', severity: 'WARNING', stepId: 'courrier', stepName: 'Courrier',
            value: 'accuse (dossierFields.motfi)', source: 'documentTemplates' },
        ],
      }))
    }
    if (path === '/api/dossier-types/CONGE' && method === 'PATCH') {
      activated = request.postDataJSON()
      return route.fulfill(json({ ...type, active: true }))
    }
    if (path === '/api/parcours/conge') return route.fulfill(json(parcours))
    if (path === '/api/parcours/preview' || path === '/api/parcours/conge/compile') {
      return route.fulfill(json({ xml, sha256: 'a'.repeat(64), warnings: [], draftWritten: true, replacedExistingDraft: false, draftUpdatedAt: '2026-12-23T10:00:00Z' }))
    }
    if (path === '/api/admin/drafts/BPMN/conge/publish') return route.fulfill(json({ id: 'p1', artifactKey: 'conge' }))
    if (path === '/api/workflow-bpmn-deployments/conge/xml' || path === '/api/workflow-bpmn-deployments/info') return route.fulfill({ status: 204 })
    if (path === '/api/admin/drafts' || path === '/api/parcours' || path === '/api/user-groups') return route.fulfill(json([]))
    return route.fulfill(json(emptyPage))
  })

  await openApp(page)
  await page.getByRole('link', { name: 'Mise en service' }).click()
  await page.getByRole('link', { name: 'Congé (CONGE)' }).click()
  await page.getByTestId('setup-tab-launch').click()
  await page.getByTestId('setup-go').click()

  // L'avertissement n'empêche pas l'activation : le type passe en service quand même.
  await expect(page.getByTestId('setup-done')).toBeVisible()
  expect(activated).toEqual({ active: true })
  const findings = page.getByTestId('setup-findings')
  await expect(findings).toContainText('Avertissement')
  await expect(findings).toContainText('dossierFields.motfi')
  await expect(findings).toContainText('Courrier')
  await expect(findings.getByRole('link')).toHaveAttribute('href', '/admin/templates')
})

// #315 (D-PARCOURS-HTTP) : une étape connecteur `http-rest` choisit une opération du contrat et écrit sa requête.
test('E2E-SETUP-5 a connector step picks a contract operation, writes its request and maps the outputs', async ({ page }) => {
  await mockSession(page)
  const type = { id: 't9', tenantId: 't', code: 'CONGE', label: 'Congé', workflowKey: 'conge', active: false, fieldDefinitions: [] }
  const emptyPage = { content: [], page: 0, size: 100, totalElements: 0, totalPages: 0 }
  const instanceId = 'aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeee01'
  const connector = { id: instanceId, name: 'ERP', connectorType: 'http-rest', enabled: true }
  const contract = { operations: [
    { operationId: 'getUser', method: 'GET', pathTemplate: '/api/users/{id}', summary: null },
    { operationId: 'dropTable', method: 'POST', pathTemplate: '/api/drop', summary: null },
  ] }
  let saved: { definition?: { steps?: { kind?: string; id?: string; next?: string | null; params?: Record<string, string> }[] } } | null = null

  await page.route(/\/api\/(dossier-types|document-templates|notification-templates|parcours|user-groups|workflow-bpmn-deployments|admin\/drafts|task-question-schemas|connectors|connector-definitions)/, async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const method = request.method()
    if (path === '/api/dossier-types') return route.fulfill(json({ ...emptyPage, content: [type] }))
    if (path === '/api/dossier-types/CONGE/group-acl') return route.fulfill(json([]))
    if (path === `/api/connectors/${instanceId}` && method === 'GET') return route.fulfill(json(connector))
    if (path === `/api/connectors/${instanceId}/contract` && method === 'GET') return route.fulfill(json(contract))
    if (path === '/api/connectors') return route.fulfill(json(emptyPage))
    if (path === '/api/parcours/conge' && method === 'PUT') {
      saved = request.postDataJSON()
      return route.fulfill(json({ key: 'conge', version: 1, updatedAt: 't', updatedBy: 'u', ...saved }))
    }
    if (path === '/api/parcours/conge') return route.fulfill(json({ status: 404 }, 404))
    if (path === '/api/parcours' || path === '/api/admin/drafts') return route.fulfill(json([]))
    if (path === '/api/workflow-bpmn-deployments/conge/xml' || path === '/api/workflow-bpmn-deployments/info') return route.fulfill({ status: 204 })
    return route.fulfill(json(emptyPage))
  })
  await page.route('**/api/bpmn-building-blocks/references/connectorInstances', (route) =>
    route.fulfill(json([{ value: instanceId, label: 'ERP (http-rest)' }])))

  await openApp(page)
  await page.goto('/admin/setup/CONGE')
  await page.getByTestId('setup-tab-steps').click()

  await page.getByTestId('step-add').click()
  await page.getByTestId('step-kind').selectOption('CONNECTOR')
  await page.getByTestId('param-connectorInstanceId').selectOption(instanceId)
  await expect(page.getByTestId('param-connectorOperation')).toBeVisible()
  await page.getByTestId('param-connectorOperation').selectOption('getUser')
  await page.getByTestId('param-connectorRequest').fill('{"body": {"name": dossier.fields.libelle}}')
  await expect(page.getByTestId('connector-secrets-hint')).toContainText('connecteur')
  // « Mapper les sorties » insère juste après une étape « Renseigner des champs ».
  await page.getByTestId('add-output-mapping').click()
  await expect(page.getByTestId('step-kind')).toHaveCount(2)
  await page.getByTestId('setup-next').click()

  // L'enregistrement part au clic : la réponse peut arriver après (attente par sondage).
  await expect.poll(() => saved?.definition?.steps?.[0].params).toEqual({
    connectorInstanceId: instanceId,
    connectorOperation: 'getUser',
    connectorRequest: '{"body": {"name": dossier.fields.libelle}}',
  })
  expect(saved?.definition?.steps?.[1].kind).toBe('MAP_FIELDS')
  // Relecture #315 (point 1) : un `next` null reste null — l'étape insérée suit déjà dans l'ordre.
  expect(saved?.definition?.steps?.[0].next).toBe(null)
})

// #315 lot 2 — le bloc « Rappel et expiration » d'une question : replié par défaut, durée en nombre et unité avec
// ISO en repli, destinataire du rappel proposé depuis les champs du type, expiration vers la fin.
test('E2E-SETUP-6 a question step sets a reminder and an expiration in the folded timers block', async ({ page }) => {
  await mockSession(page)
  const type = {
    id: 't9', tenantId: 't', code: 'CONGE', label: 'Congé', workflowKey: 'conge', active: false,
    fieldDefinitions: [{ name: 'email', label: 'Adresse e-mail', type: 'STRING', required: true }],
  }
  const emptyPage = { content: [], page: 0, size: 100, totalElements: 0, totalPages: 0 }
  let saved: { definition?: { steps?: { kind?: string; params?: Record<string, string> }[] } } | null = null

  await page.route(/\/api\/(dossier-types|document-templates|notification-templates|parcours|user-groups|workflow-bpmn-deployments|admin\/drafts|task-question-schemas|workflow-type-configs)/, async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const method = request.method()
    if (path === '/api/dossier-types') return route.fulfill(json({ ...emptyPage, content: [type] }))
    if (path === '/api/dossier-types/CONGE/group-acl') return route.fulfill(json([]))
    if (path === '/api/parcours/conge' && method === 'PUT') {
      saved = request.postDataJSON()
      return route.fulfill(json({ key: 'conge', version: 1, updatedAt: 't', updatedBy: 'u', ...saved }))
    }
    if (path === '/api/parcours/conge') return route.fulfill(json({ status: 404 }, 404))
    if (path === '/api/parcours' || path === '/api/admin/drafts') return route.fulfill(json([]))
    if (path === '/api/workflow-bpmn-deployments/conge/xml' || path === '/api/workflow-bpmn-deployments/info') return route.fulfill({ status: 204 })
    return route.fulfill(json(emptyPage))
  })

  await openApp(page)
  await page.goto('/admin/setup/CONGE')
  await page.getByTestId('setup-tab-steps').click()

  await page.getByTestId('step-add').click()
  // Le bloc est replié tant qu'aucun minuteur n'est réglé.
  await expect(page.getByTestId('param-reminderAfter-amount')).toBeHidden()
  await page.getByTestId('step-timers').locator('summary').click()

  // Rappel : durée en nombre et unité, ISO synchronisé en repli.
  await page.getByTestId('param-reminderAfter-amount').fill('2')
  await expect(page.getByTestId('param-reminderAfter-iso')).toHaveValue('PT2H')
  await page.getByTestId('param-reminderAfter-unit').selectOption('days')
  await expect(page.getByTestId('param-reminderAfter-iso')).toHaveValue('P2D')
  await page.getByTestId('param-reminderTo').selectOption('dossierField:email')
  await page.getByTestId('param-reminderSubject').fill('Votre avis est attendu')
  await page.getByTestId('param-reminderBody').fill('Merci de répondre à la question.')

  // Expiration : la durée, puis la cible — la fin du parcours.
  await page.getByTestId('param-timeoutAfter-amount').fill('1')
  await page.getByTestId('param-timeoutAfter-unit').selectOption('days')
  await page.getByTestId('param-timeoutNext').selectOption('end')

  await page.getByTestId('setup-next').click()
  await expect.poll(() => saved?.definition?.steps?.[0].params).toMatchObject({
    reminderAfter: 'P2D',
    reminderTo: 'dossierField:email',
    reminderSubject: 'Votre avis est attendu',
    reminderBody: 'Merci de répondre à la question.',
    timeoutAfter: 'P1D',
    timeoutNext: 'end',
  })
})

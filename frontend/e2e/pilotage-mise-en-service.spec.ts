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

  // Documents et notifications sont facultatifs.
  await page.getByTestId('setup-next').click()
  await page.getByTestId('setup-next').click()

  await page.getByTestId('step-add').click()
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

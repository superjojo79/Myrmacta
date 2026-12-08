import { beforeEach, describe, expect, it, vi } from 'vitest'
import axios from 'axios'
import { listMyTasks, completeTask } from './tasks'
import { listDossierTypes, grantDossierTypeAcl } from './dossierTypes'
import { getWorkflowDiagram, listWorkflowTypeConfigs } from './workflows'
import { listConnectors, listDocumentTemplates, listEboxFailures } from './admin'
import { downloadElementContent, elementContentUrl } from './elements'
import { previewHtml, previewPdf } from './documents'
import { toProblemDetail, configureHttpClient, resolveApiBaseUrl } from './http'
import { asPage } from './page'

vi.mock('axios')

describe('api modules', () => {
  beforeEach(() => {
    vi.mocked(axios.get).mockReset()
    vi.mocked(axios.post).mockReset()
  })

  it('tasks client calls mine and complete', async () => {
    vi.mocked(axios.get).mockResolvedValue({ data: [] })
    vi.mocked(axios.post).mockResolvedValue({})
    await listMyTasks()
    await completeTask('t1', {})
    expect(axios.get).toHaveBeenCalledWith('/api/workflow-tasks/mine', {
      params: { page: undefined, size: undefined },
    })
    expect(axios.post).toHaveBeenCalledWith('/api/workflow-tasks/t1/complete', { variables: {} })
  })

  it('dossierTypes and workflows clients', async () => {
    vi.mocked(axios.get).mockResolvedValue({ data: asPage([]) })
    vi.mocked(axios.post).mockResolvedValue({})
    await listDossierTypes()
    await grantDossierTypeAcl('CLAIM', 'u1', 'VIEW')
    await getWorkflowDiagram('l1')
    await listWorkflowTypeConfigs()
    expect(axios.get).toHaveBeenCalledWith('/api/dossier-types', { params: {} })
    expect(axios.get).toHaveBeenCalledWith('/api/workflow-links/l1/diagram')
  })

  it('admin and elements clients', async () => {
    vi.mocked(axios.get).mockResolvedValue({ data: asPage([]) })
    await listConnectors()
    expect(Object.keys(vi.mocked(axios.get).mock.calls.at(-1)![1].params as object)).toEqual([])
    await listConnectors({ page: 0, size: 0 })
    expect(vi.mocked(axios.get).mock.calls.at(-1)![1].params).toEqual({ page: 0, size: 0 })
    await listDocumentTemplates()
    vi.mocked(axios.get).mockResolvedValue({ data: [{ messageId: 'm/1', failureCount: 2 }] })
    await expect(listEboxFailures('m/1')).resolves.toEqual([{ messageId: 'm/1', failureCount: 2 }])
    expect(axios.get).toHaveBeenCalledWith('/api/connectors/m%2F1/ebox-failures')
    vi.mocked(axios.get).mockResolvedValue({ data: new Blob() })
    await downloadElementContent('e1')
    expect(elementContentUrl('e1')).toContain('/api/dossier-elements/e1/content')
  })

  it('documents preview client posts html and pdf', async () => {
    vi.mocked(axios.post).mockResolvedValueOnce({ data: '<p>ok</p>' })
    await previewHtml({ htmlContent: '<p>x</p>', variables: { title: 'T' } })
    expect(axios.post).toHaveBeenCalledWith(
      '/api/documents/preview',
      { htmlContent: '<p>x</p>', variables: { title: 'T' } },
      { responseType: 'text', signal: undefined },
    )
    vi.mocked(axios.post).mockResolvedValueOnce({ data: new Blob() })
    await previewPdf({ htmlContent: '<p>x</p>' })
    expect(axios.post).toHaveBeenCalledWith(
      '/api/documents/preview/pdf',
      { htmlContent: '<p>x</p>' },
      { responseType: 'blob' },
    )
  })

  it('maps ProblemDetail and configures http', () => {
    configureHttpClient()
    expect(axios.defaults.withCredentials).toBe(true)
    expect(toProblemDetail({ response: { data: { title: 'x', status: 400 }, status: 400 } })).toEqual({
      title: 'x',
      status: 400,
    })
    expect(resolveApiBaseUrl('http://localhost/tenant_dev/')).toBe('/tenant_dev')
  })
})

import axios from 'axios'
import type { Connector, DocumentTemplate } from './types'
import type { AdminListParams } from './dossierTypes'
import { listAllPages, type Page } from './page'

export async function listDocumentTemplates(
  templateKey?: string,
  includeContent = false,
  params: AdminListParams = {},
): Promise<Page<DocumentTemplate>> {
  const { data } = await axios.get<Page<DocumentTemplate>>('/api/document-templates', {
    params: {
      templateKey,
      includeContent,
      page: params.page,
      size: params.size,
    },
  })
  return data
}

export async function createDocumentTemplate(payload: {
  templateKey: string
  variantKey?: string
  locale?: string
  label: string
  htmlContent: string
}): Promise<DocumentTemplate> {
  const { data } = await axios.post<DocumentTemplate>('/api/document-templates', payload)
  return data
}

export async function updateDocumentTemplate(
  id: string,
  payload: { label?: string; htmlContent?: string },
): Promise<DocumentTemplate> {
  const { data } = await axios.patch<DocumentTemplate>(`/api/document-templates/${id}`, payload)
  return data
}

export async function activateDocumentTemplate(id: string): Promise<DocumentTemplate> {
  const { data } = await axios.post<DocumentTemplate>(`/api/document-templates/${id}/activate`)
  return data
}

export async function archiveDocumentTemplate(id: string): Promise<DocumentTemplate> {
  const { data } = await axios.post<DocumentTemplate>(`/api/document-templates/${id}/archive`)
  return data
}

export async function newDocumentTemplateVersion(id: string): Promise<DocumentTemplate> {
  const { data } = await axios.post<DocumentTemplate>(`/api/document-templates/${id}/new-version`)
  return data
}

export type ConfigFieldType =
  | 'STRING'
  | 'PASSWORD'
  | 'URL'
  | 'INTEGER'
  | 'BOOLEAN'
  | 'SELECT'
  | 'SECRET_TEXTAREA'
  | 'JSON'

export interface ConfigField {
  name: string
  label: string
  type: ConfigFieldType
  required: boolean
  defaultValue?: string | null
  options?: string[]
  helpText?: string | null
}

export interface ConnectorDefinition {
  type: string
  label?: string
  capability?: string
  configSchema?: ConfigField[]
}

export async function listConnectorDefinitions(): Promise<ConnectorDefinition[]> {
  return listAllPages((page, size) =>
    axios
      .get<Page<ConnectorDefinition>>('/api/connector-definitions', { params: { page, size } })
      .then((response) => response.data),
  )
}

export async function listConnectors(params: AdminListParams = {}): Promise<Page<Connector>> {
  const query: Record<string, number> = {}
  if (params.page != null) query.page = params.page
  if (params.size != null) query.size = params.size
  const { data } = await axios.get<Page<Connector>>('/api/connectors', { params: query })
  return data
}

/** Lit une instance de connecteur (nom, type, configuration non secrète) ; réservé aux administrateurs du tenant. */
export async function getConnector(id: string): Promise<Connector> {
  const { data } = await axios.get<Connector>(`/api/connectors/${encodeURIComponent(id)}`)
  return data
}

export async function createConnector(payload: {
  name: string
  connectorType: string
  enabled?: boolean
  config?: Record<string, unknown>
}): Promise<Connector> {
  const { data } = await axios.post<Connector>('/api/connectors', payload)
  return data
}

export async function updateConnector(
  id: string,
  payload: {
    name?: string
    enabled?: boolean
    config?: Record<string, unknown>
    restore?: boolean
  },
): Promise<Connector> {
  const { data } = await axios.patch<Connector>(`/api/connectors/${id}`, payload)
  return data
}

export async function deleteConnector(id: string): Promise<void> {
  await axios.delete(`/api/connectors/${id}`)
}

/** Message eBox que la lecture n'arrive pas à prendre en charge (TODO §165). */
export interface EboxFailure {
  registryId: string
  messageId: string
  failureCount: number
  lastFailureAt: string
  reason: string
}

export async function listEboxFailures(id: string): Promise<EboxFailure[]> {
  const { data } = await axios.get<EboxFailure[]>(`/api/connectors/${encodeURIComponent(id)}/ebox-failures`)
  return data
}

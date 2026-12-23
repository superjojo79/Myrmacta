import type { ReadinessFinding } from '@/api/dossierTypes'

export interface FixLink {
  path: string
  query?: Record<string, string>
}

const BY_SOURCE: Record<string, string> = {
  documentTemplates: '/admin/templates',
  notificationTemplates: '/admin/notification-templates',
  connectorInstances: '/admin/connectors',
  connectorOperations: '/admin/connectors',
  eboxSenders: '/admin/connectors',
  notificationWebhooks: '/admin/notification-webhooks',
  dossierTypes: '/admin/dossier-types',
  workflowTypes: '/admin/workflow-types',
  workflowStatuses: '/admin/workflow-types',
  dmnTables: '/admin/dmn-editor',
  questionSchemas: '/admin/task-question-schemas',
  userGroups: '/admin/user-groups',
}

const BY_CHECK: Record<string, string> = {
  TYPE_INACTIVE: '/admin/dossier-types',
  NO_ACCESS: '/admin/dossier-types',
  GROUP_WITHOUT_ACCESS: '/admin/dossier-types',
  GROUP_PARTIAL_ACCESS: '/admin/dossier-types',
  CALENDAR_WITHOUT_HOLIDAYS: '/admin/dossier-types',
  SLA_ALERTS_OFF: '/admin/dossier-types',
  WORKFLOW_CONFIG_MISSING: '/admin/workflow-types',
  PROCESS_MISSING: '/admin/bpmn-editor',
  PROCESS_DRAFT_PENDING: '/admin/drafts',
  PROCESS_DRAFT_NEWER: '/admin/drafts',
  DECISION_DRAFT_PENDING: '/admin/drafts',
  STEP_WITHOUT_ASSIGNEE: '/admin/bpmn-editor',
}

/** L'écran qui permet de corriger un écart. Le contrôle prime sur la ressource : un accès manquant se règle sur le type. */
export function fixLink(finding: ReadinessFinding, workflowKey: string): FixLink | null {
  const path = BY_CHECK[finding.check] ?? BY_SOURCE[finding.source ?? '']
  if (!path) return null
  if (path === '/admin/bpmn-editor') return { path, query: { processDefinitionKey: workflowKey } }
  if (path === '/admin/dmn-editor' && finding.value) return { path, query: { decisionKey: finding.value } }
  return { path }
}

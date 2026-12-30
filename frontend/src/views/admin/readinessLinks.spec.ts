import { describe, expect, it } from 'vitest'
import type { ReadinessFinding } from '@/api/dossierTypes'
import { fixLink } from './readinessLinks'

function finding(check: string, source: string | null = null, value: string | null = null): ReadinessFinding {
  return { check, severity: 'BLOCKER', stepId: null, stepName: null, value, source }
}

describe('fixLink', () => {
  it.each([
    ['TYPE_INACTIVE', '/admin/dossier-types'],
    ['NO_ACCESS', '/admin/dossier-types'],
    ['GROUP_WITHOUT_ACCESS', '/admin/dossier-types'],
    ['GROUP_PARTIAL_ACCESS', '/admin/dossier-types'],
    ['CALENDAR_WITHOUT_HOLIDAYS', '/admin/dossier-types'],
    ['SLA_ALERTS_OFF', '/admin/dossier-types'],
    ['WORKFLOW_CONFIG_MISSING', '/admin/workflow-types'],
    ['PROCESS_DRAFT_PENDING', '/admin/drafts'],
    ['PROCESS_DRAFT_NEWER', '/admin/drafts'],
    ['DECISION_DRAFT_PENDING', '/admin/drafts'],
  ])('sends %s to %s', (check, path) => {
    expect(fixLink(finding(check, 'userGroups', 'x'), 'wf')).toEqual({ path })
  })

  it.each([
    ['documentTemplates', '/admin/templates'],
    ['notificationTemplates', '/admin/notification-templates'],
    ['connectorInstances', '/admin/connectors'],
    ['connectorOperations', '/admin/connectors'],
    ['eboxSenders', '/admin/connectors'],
    ['notificationWebhooks', '/admin/notification-webhooks'],
    ['dossierTypes', '/admin/dossier-types'],
    ['workflowTypes', '/admin/workflow-types'],
    ['workflowStatuses', '/admin/workflow-types'],
    ['questionSchemas', '/admin/task-question-schemas'],
    ['userGroups', '/admin/user-groups'],
  ])('sends a missing %s resource to %s', (source, path) => {
    expect(fixLink(finding('REFERENCE_MISSING', source, 'x'), 'wf')).toEqual({ path })
  })

  it('sends a template citing an unknown field to the template editor', () => {
    expect(fixLink(finding('TEMPLATE_UNKNOWN_FIELD', 'documentTemplates', 'lettre (dossierFields.motfi)'), 'wf'))
      .toEqual({ path: '/admin/templates' })
  })

  it('opens the diagram of the process for process findings', () => {
    for (const check of ['PROCESS_MISSING', 'STEP_WITHOUT_ASSIGNEE']) {
      expect(fixLink(finding(check), 'wf')).toEqual({
        path: '/admin/bpmn-editor',
        query: { processDefinitionKey: 'wf' },
      })
    }
  })

  it('opens the decision table by its key', () => {
    expect(fixLink(finding('DECISION_MISSING', 'dmnTables', 'route'), 'wf')).toEqual({
      path: '/admin/dmn-editor',
      query: { decisionKey: 'route' },
    })
    expect(fixLink(finding('DECISION_MISSING', 'dmnTables'), 'wf')).toEqual({ path: '/admin/dmn-editor' })
  })

  it('offers no link when nothing is known about the finding', () => {
    expect(fixLink(finding('SOMETHING_NEW'), 'wf')).toBeNull()
    expect(fixLink(finding('SOMETHING_NEW', 'unknown'), 'wf')).toBeNull()
  })
})

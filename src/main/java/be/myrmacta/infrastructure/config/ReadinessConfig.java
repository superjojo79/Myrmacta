package be.myrmacta.infrastructure.config;

import be.myrmacta.domain.connector.port.out.ConnectorCatalog;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.deadline.port.out.TenantCalendarRepository;
import be.myrmacta.domain.document.port.out.DocumentTemplateRepository;
import be.myrmacta.domain.document.port.out.TemplateFieldReferences;
import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.port.out.DossierTypeAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeGroupAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.notification.template.port.out.NotificationTemplateRepository;
import be.myrmacta.domain.readiness.port.in.AssessDossierTypeReadinessUseCase;
import be.myrmacta.domain.readiness.usecase.AssessDossierTypeReadinessUseCaseImpl;
import be.myrmacta.domain.reporting.port.out.TenantSlaSettingsRepository;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.domain.workflow.palette.port.out.BlockReferenceLookupPort;
import be.myrmacta.domain.workflow.port.out.BpmnDraftRepository;
import be.myrmacta.domain.workflow.port.out.BpmnParserPort;
import be.myrmacta.domain.workflow.port.out.DmnDeploymentPort;
import be.myrmacta.domain.workflow.port.out.DmnDraftRepository;
import be.myrmacta.domain.workflow.port.out.TaskQuestionSchemaRepository;
import be.myrmacta.domain.workflow.port.out.WorkflowDeploymentPort;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** §183 — bilan de mise en service. */
@Configuration
class ReadinessConfig {

    @Bean
    AssessDossierTypeReadinessUseCase assessDossierTypeReadinessUseCase(
            TenantProperties tenantProperties,
            TenantAdminGuard guard,
            DossierTypeRepository dossierTypes,
            DossierTypeAclRepository personalAccess,
            DossierTypeGroupAclRepository groupAccess,
            UserGroupsUseCase groups,
            WorkflowTypeConfigRepository workflowConfigs,
            WorkflowDeploymentPort deployments,
            BpmnDraftRepository bpmnDrafts,
            BpmnParserPort bpmn,
            BlockReferenceLookupPort references,
            DmnDeploymentPort decisions,
            DmnDraftRepository dmnDrafts,
            TaskQuestionSchemaRepository questionSchemas,
            DocumentTemplateRepository documentTemplates,
            TemplateFieldReferences templateFieldReferences,
            NotificationTemplateRepository notificationTemplates,
            ConnectorInstanceRepository connectors,
            ConnectorCatalog connectorCatalog,
            TenantCalendarRepository calendar,
            TenantSlaSettingsRepository slaSettings) {
        return new AssessDossierTypeReadinessUseCaseImpl(tenantProperties.id(), guard,
                new AssessDossierTypeReadinessUseCaseImpl.Sources(
                        dossierTypes, personalAccess, groupAccess, groups, workflowConfigs, deployments, bpmnDrafts, bpmn,
                        references, decisions, dmnDrafts, questionSchemas, documentTemplates, templateFieldReferences,
                        notificationTemplates, connectors, connectorCatalog, calendar, slaSettings));
    }
}

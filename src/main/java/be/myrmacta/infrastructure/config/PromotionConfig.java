package be.myrmacta.infrastructure.config;

import be.myrmacta.domain.connector.port.in.ManageConnectorInstanceUseCase;
import be.myrmacta.domain.connector.port.out.ConnectorCatalog;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.deadline.port.in.ManageDeadlineUseCase;
import be.myrmacta.domain.deadline.port.out.TenantCalendarRepository;
import be.myrmacta.domain.document.port.in.CreateDocumentTemplateUseCase;
import be.myrmacta.domain.document.port.out.DocumentTemplateRepository;
import be.myrmacta.domain.document.port.out.TemplateSyntaxChecker;
import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.port.in.CheckDossierTypeSchemaCompatibilityUseCase;
import be.myrmacta.domain.dossier.port.in.CreateDossierTypeUseCase;
import be.myrmacta.domain.dossier.port.in.UpdateDossierTypeUseCase;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.promotion.artifact.AdditionalArtifacts;
import be.myrmacta.domain.promotion.artifact.DocumentTemplateArtifacts;
import be.myrmacta.domain.notification.template.port.in.CreateNotificationTemplateUseCase;
import be.myrmacta.domain.notification.template.port.out.NotificationTemplateChecker;
import be.myrmacta.domain.notification.template.port.out.NotificationTemplateRepository;
import be.myrmacta.domain.promotion.artifact.GroupReferenceCheck;
import be.myrmacta.domain.promotion.artifact.NotificationTemplateArtifacts;
import be.myrmacta.domain.promotion.artifact.ParcoursArtifacts;
import be.myrmacta.domain.promotion.artifact.TypeSettingsArtifacts;
import be.myrmacta.domain.promotion.artifact.UserGroupArtifacts;
import be.myrmacta.domain.mailroom.port.in.ManageReplyWorkflowUseCase;
import be.myrmacta.domain.parcours.port.in.ManageParcoursUseCase;
import be.myrmacta.domain.parcours.port.out.ParcoursRepository;
import be.myrmacta.domain.promotion.port.in.ExportConfigurationUseCase;
import be.myrmacta.domain.promotion.port.in.ImportConfigurationUseCase;
import be.myrmacta.domain.promotion.port.out.ArtifactCodec;
import be.myrmacta.domain.promotion.port.out.ConfigImportLogRepository;
import be.myrmacta.domain.promotion.port.out.ConfigurationBundleCodec;
import be.myrmacta.domain.promotion.usecase.ExportConfigurationUseCaseImpl;
import be.myrmacta.domain.promotion.usecase.ImportConfigurationUseCaseImpl;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.domain.workflow.port.in.ProposeDraftUseCase;
import be.myrmacta.domain.workflow.port.in.SaveTaskQuestionSchemaUseCase;
import be.myrmacta.domain.workflow.port.in.SaveWorkflowTypeConfigUseCase;
import be.myrmacta.domain.workflow.port.out.BpmnParserPort;
import be.myrmacta.domain.workflow.port.out.DmnDeploymentPort;
import be.myrmacta.domain.workflow.port.out.DmnParserPort;
import be.myrmacta.domain.workflow.port.out.TaskQuestionSchemaRepository;
import be.myrmacta.domain.workflow.port.out.WorkflowDeploymentPort;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;
import be.myrmacta.infrastructure.promotion.JsonArtifactCodec;
import be.myrmacta.infrastructure.promotion.XmlGroupReferenceExtractor;
import be.myrmacta.infrastructure.promotion.ZipConfigurationBundleCodec;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** TODO §83 (D4) — export, plan à blanc et import de bundles de configuration. */
@Configuration
class PromotionConfig {

    @Bean
    ArtifactCodec artifactCodec() {
        return new JsonArtifactCodec();
    }

    @Bean
    ConfigurationBundleCodec configurationBundleCodec() {
        return new ZipConfigurationBundleCodec();
    }

    /** TODO §117 — artefacts de la tranche 2, partagés par l'export et l'import. */
    @Bean
    AdditionalArtifacts additionalPromotionArtifacts(
            TenantProperties tenantProperties,
            UserGroupsUseCase userGroups,
            ArtifactCodec codec,
            DossierTypeRepository types,
            WorkflowTypeConfigRepository workflowConfigs,
            ManageReplyWorkflowUseCase replyWorkflows,
            ManageDeadlineUseCase deadlines,
            TenantCalendarRepository calendars,
            DocumentTemplateRepository templates,
            CreateDocumentTemplateUseCase createTemplate,
            TemplateSyntaxChecker templateSyntax,
            ParcoursRepository parcoursRepository,
            ManageParcoursUseCase manageParcours,
            WorkflowDeploymentPort workflowDeployment,
            be.myrmacta.domain.parcours.port.out.ConnectorRequestParser requestParser,
            NotificationTemplateRepository notificationTemplates,
            CreateNotificationTemplateUseCase createNotificationTemplate,
            NotificationTemplateChecker notificationTemplateChecker,
            NotificationTemplateProperties notificationTemplateProperties,
            be.myrmacta.domain.promotion.port.out.UiAppRepository uiAppRepository,
            be.myrmacta.domain.promotion.port.out.UiValidator uiValidator) {
        return new AdditionalArtifacts(new UserGroupArtifacts(userGroups, codec),
                new GroupReferenceCheck(new XmlGroupReferenceExtractor()),
                new TypeSettingsArtifacts(tenantProperties.id(), codec, types, workflowConfigs, replyWorkflows, deadlines, calendars),
                new DocumentTemplateArtifacts(tenantProperties.id(), codec, templates, createTemplate, templateSyntax,
                        DocumentConfig.MAX_HTML_BYTES),
                new ParcoursArtifacts(tenantProperties.id(), codec, parcoursRepository, manageParcours, workflowDeployment, requestParser),
                new NotificationTemplateArtifacts(tenantProperties.id(), codec, notificationTemplates,
                        createNotificationTemplate, notificationTemplateChecker, notificationTemplateProperties.limits()),
                new be.myrmacta.domain.promotion.artifact.UiAppArtifacts(tenantProperties.id(), codec, uiAppRepository, uiValidator,
                        java.time.Instant::now));
    }

    @Bean
    ExportConfigurationUseCase exportConfigurationUseCase(
            TenantProperties tenantProperties,
            @Value("${app.version:}") String appVersion,
            TenantAdminGuard guard,
            ArtifactCodec codec,
            DossierTypeRepository types,
            TaskQuestionSchemaRepository schemas,
            ConnectorInstanceRepository connectors,
            ConnectorCatalog catalog,
            DmnDeploymentPort dmnDeployment,
            WorkflowTypeConfigRepository workflowConfigs,
            WorkflowDeploymentPort workflowDeployment,
            AdditionalArtifacts additional) {
        return new ExportConfigurationUseCaseImpl(tenantProperties.id(), appVersion, Clock.systemUTC(), guard, codec, types, schemas,
                connectors, catalog, dmnDeployment, workflowConfigs, workflowDeployment, additional);
    }

    @Bean
    ImportConfigurationUseCase importConfigurationUseCase(
            TenantProperties tenantProperties,
            TenantAdminGuard guard,
            ArtifactCodec codec,
            DossierTypeRepository types,
            CreateDossierTypeUseCase createType,
            UpdateDossierTypeUseCase updateType,
            CheckDossierTypeSchemaCompatibilityUseCase compatibility,
            TaskQuestionSchemaRepository schemas,
            SaveTaskQuestionSchemaUseCase saveSchema,
            ConnectorInstanceRepository connectors,
            ManageConnectorInstanceUseCase manageConnector,
            ConnectorCatalog catalog,
            DmnDeploymentPort dmnDeployment,
            DmnParserPort dmnParser,
            WorkflowDeploymentPort workflowDeployment,
            BpmnParserPort bpmnParser,
            WorkflowTypeConfigRepository workflowConfigs,
            SaveWorkflowTypeConfigUseCase saveWorkflowConfig,
            ProposeDraftUseCase propose,
            ConfigImportLogRepository journal,
            AdditionalArtifacts additional,
            be.myrmacta.domain.promotion.port.in.ExportConfigurationUseCase exporter,
            be.myrmacta.domain.overlay.port.out.OverlayRuntimePort overlays) {
        be.myrmacta.domain.promotion.port.out.OverlayReferenceExtractor overlayReferences =
                new be.myrmacta.infrastructure.promotion.XmlOverlayReferenceExtractor();
        // §163 (D-OVERLAY-REQUIRES) : les overlays requis par le bundle sont vérifiés avant tout plan et toute écriture
        return new be.myrmacta.domain.promotion.usecase.OverlayCheckedImportUseCaseImpl(guard, overlays, overlayReferences,
                new ImportConfigurationUseCaseImpl(tenantProperties.id(), Clock.systemUTC(), guard, codec, types, createType, updateType,
                        compatibility, schemas, saveSchema, connectors, manageConnector, catalog, dmnDeployment, dmnParser,
                        workflowDeployment, bpmnParser, workflowConfigs, saveWorkflowConfig, propose, journal, additional, exporter));
    }

    @Bean
    be.myrmacta.domain.promotion.port.in.UiAppQueryUseCase uiAppQueryUseCase(
            TenantProperties tenantProperties,
            be.myrmacta.domain.promotion.port.out.UiAppRepository uiAppRepository,
            be.myrmacta.domain.promotion.port.out.UiAppAccessRepository uiAppAccessRepository,
            be.myrmacta.domain.user.port.in.UserGroupsUseCase userGroupsUseCase) {
        return new be.myrmacta.domain.promotion.usecase.UiAppQueryUseCaseImpl(
                tenantProperties.id(), uiAppRepository, uiAppAccessRepository, userGroupsUseCase);
    }

    @Bean
    be.myrmacta.domain.promotion.port.in.UiAppAccessUseCase uiAppAccessUseCase(
            TenantProperties tenantProperties,
            be.myrmacta.domain.promotion.port.out.UiAppRepository uiAppRepository,
            be.myrmacta.domain.promotion.port.out.UiAppAccessRepository uiAppAccessRepository,
            be.myrmacta.domain.user.port.in.UserGroupsUseCase userGroupsUseCase) {
        return new be.myrmacta.domain.promotion.usecase.UiAppAccessUseCaseImpl(
                tenantProperties.id(), uiAppRepository, uiAppAccessRepository, userGroupsUseCase);
    }
}

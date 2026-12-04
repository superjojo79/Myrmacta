package be.myrmacta.infrastructure.palette;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.connector.model.ConnectorCapability;
import be.myrmacta.domain.connector.model.ConnectorDefinition;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.out.ConnectorCatalog;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.document.model.DocumentTemplate;
import be.myrmacta.domain.document.model.TemplateStatus;
import be.myrmacta.domain.document.port.out.DocumentTemplateRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.notification.model.NotificationWebhookConfig;
import be.myrmacta.domain.notification.port.out.NotificationWebhookRepository;
import be.myrmacta.domain.notification.template.model.NotificationTemplate;
import be.myrmacta.domain.notification.template.port.out.NotificationTemplateRepository;
import be.myrmacta.domain.shared.PageQuery;
import be.myrmacta.domain.shared.PageResult;
import be.myrmacta.domain.workflow.palette.port.out.BlockReference;
import be.myrmacta.domain.workflow.palette.port.out.ReferenceStatus;
import be.myrmacta.domain.workflow.model.DecisionTableDeploymentInfo;
import be.myrmacta.domain.workflow.port.out.DmnDeploymentPort;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** S-REF-3, S-REF-4, S-REFCHK-1/2 (côté adaptateur) — lecture minimale des ressources du tenant. */
class BlockReferenceLookupAdapterTest {

    private static final String TENANT = "tenant_a";
    private final DocumentTemplateRepository templates = mock(DocumentTemplateRepository.class);
    private final NotificationTemplateRepository notificationTemplates = mock(NotificationTemplateRepository.class);
    private final ConnectorInstanceRepository connectors = mock(ConnectorInstanceRepository.class);
    private final ConnectorCatalog catalog = mock(ConnectorCatalog.class);
    private final NotificationWebhookRepository webhooks = mock(NotificationWebhookRepository.class);
    private final DossierTypeRepository dossierTypes = mock(DossierTypeRepository.class);
    private final WorkflowTypeConfigRepository workflows = mock(WorkflowTypeConfigRepository.class);
    private final DmnDeploymentPort dmnDeployments = mock(DmnDeploymentPort.class);
    private final be.myrmacta.domain.connector.port.out.ConnectorContractRepository contracts =
            mock(be.myrmacta.domain.connector.port.out.ConnectorContractRepository.class);
    private final BlockReferenceLookupAdapter adapter = new BlockReferenceLookupAdapter(
            templates, notificationTemplates, connectors, catalog, webhooks, dossierTypes, workflows, dmnDeployments, contracts);

    @BeforeEach
    void setUp() {
        ConnectorDefinition service = mock(ConnectorDefinition.class);
        when(service.getCapability()).thenReturn(ConnectorCapability.SERVICE);
        ConnectorDefinition trigger = mock(ConnectorDefinition.class);
        when(trigger.getCapability()).thenReturn(ConnectorCapability.TRIGGER);
        when(catalog.get("http-rest")).thenReturn(service);
        when(catalog.get("kafka")).thenReturn(trigger);
        when(catalog.get("ebox-outbound")).thenReturn(service);
    }

    /**
     * TODO §155 (revue H1, D-EBOX-SEND-BLOCK) — un compte expéditeur eBox ne sert qu'à la brique « Envoyer en eBox » : jamais
     * proposé ni accepté au déploiement pour « Appeler un connecteur », seul proposé et accepté pour la brique d'envoi.
     */
    @Test
    void anEboxSenderIsOnlyAReferenceOfTheEboxSendBlock() {
        UUID erp = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        when(connectors.listByTenantId(TENANT)).thenReturn(List.of(
                new ConnectorInstanceData(erp, TENANT, "ERP", "http-rest", true, Map.of()),
                new ConnectorInstanceData(sender, TENANT, "eBox", "ebox-outbound", true, Map.of()),
                new ConnectorInstanceData(UUID.randomUUID(), TENANT, "eBox off", "ebox-outbound", false, Map.of())));
        when(connectors.findByIdAndTenantId(erp, TENANT)).thenReturn(java.util.Optional.of(
                new ConnectorInstanceData(erp, TENANT, "ERP", "http-rest", true, Map.of())));
        when(connectors.findByIdAndTenantId(sender, TENANT)).thenReturn(java.util.Optional.of(
                new ConnectorInstanceData(sender, TENANT, "eBox", "ebox-outbound", true, Map.of())));

        assertThat(adapter.list(TENANT, "connectorInstances")).containsExactly(new BlockReference(erp.toString(), "ERP"));
        assertThat(adapter.list(TENANT, "eboxSenders")).containsExactly(new BlockReference(sender.toString(), "eBox"));
        assertThat(adapter.status(TENANT, "connectorInstances", sender.toString())).isEqualTo(ReferenceStatus.MISSING);
        assertThat(adapter.status(TENANT, "eboxSenders", sender.toString())).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "eboxSenders", erp.toString())).isEqualTo(ReferenceStatus.MISSING);
    }

    private static DocumentTemplate template(String key, String label, TemplateStatus status) {
        Instant now = Instant.now();
        return new DocumentTemplate(UUID.randomUUID(), key, null, null, label, 1, status, "<p/>", TENANT, now, now, "u");
    }

    @Test
    void templatesListOnlyActiveKeysOncePerKey() {
        when(templates.listByTenantId(TENANT, null)).thenReturn(List.of(
                template("facture", "Facture", TemplateStatus.ACTIVE),
                template("facture", "Facture v2", TemplateStatus.ACTIVE),
                template("brouillon", "Brouillon", TemplateStatus.DRAFT)));

        assertThat(adapter.list(TENANT, "documentTemplates")).containsExactly(new BlockReference("facture", "Facture"));
    }

    private static NotificationTemplate notificationTemplate(String key, String label, TemplateStatus status) {
        Instant now = Instant.now();
        return new NotificationTemplate(UUID.randomUUID(), key, null, null, label, 1, status, "Objet", "Corps", null, TENANT,
                now, now, "u");
    }

    private void stubNotificationTemplates(String key, NotificationTemplate... all) {
        when(notificationTemplates.pageByTenantId(org.mockito.ArgumentMatchers.eq(TENANT),
                org.mockito.ArgumentMatchers.eq(key), any(PageQuery.class)))
                .thenReturn(PageResult.of(List.of(all), 0, PageQuery.MAX_SIZE, all.length));
    }

    /** Issue #19 — la source {@code notificationTemplates} liste les clés ayant une version active, une fois chacune. */
    @Test
    void notificationTemplatesListOnlyActiveKeysOncePerKey() {
        stubNotificationTemplates(null,
                notificationTemplate("accuse", "Accusé", TemplateStatus.ACTIVE),
                notificationTemplate("accuse", "Accusé v2", TemplateStatus.ACTIVE),
                notificationTemplate("brouillon", "Brouillon", TemplateStatus.DRAFT),
                notificationTemplate("vieux", "Vieux", TemplateStatus.ARCHIVED));

        assertThat(adapter.list(TENANT, "notificationTemplates")).containsExactly(new BlockReference("accuse", "Accusé"));
    }

    @Test
    void notificationTemplateStatusDistinguishesActiveDraftOnlyAndMissing() {
        stubNotificationTemplates("actif", notificationTemplate("actif", "A", TemplateStatus.ACTIVE));
        stubNotificationTemplates("brouillon", notificationTemplate("brouillon", "B", TemplateStatus.DRAFT));
        stubNotificationTemplates("archive", notificationTemplate("archive", "C", TemplateStatus.ARCHIVED));
        stubNotificationTemplates("absent");

        assertThat(adapter.status(TENANT, "notificationTemplates", "actif")).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "notificationTemplates", "brouillon")).isEqualTo(ReferenceStatus.INACTIVE);
        assertThat(adapter.status(TENANT, "notificationTemplates", "archive")).isEqualTo(ReferenceStatus.MISSING);
        assertThat(adapter.status(TENANT, "notificationTemplates", "absent")).isEqualTo(ReferenceStatus.MISSING);
    }

    @Test
    void connectorsListOnlyEnabledServiceInstances() {
        UUID ok = UUID.randomUUID();
        when(connectors.listByTenantId(TENANT)).thenReturn(List.of(
                new ConnectorInstanceData(ok, TENANT, "ERP", "http-rest", true, Map.of("token", "secret")),
                new ConnectorInstanceData(UUID.randomUUID(), TENANT, "Off", "http-rest", false, Map.of()),
                new ConnectorInstanceData(UUID.randomUUID(), TENANT, "Trigger", "kafka", true, Map.of()),
                new ConnectorInstanceData(UUID.randomUUID(), TENANT, "Inconnu", "gone", true, Map.of())));
        when(catalog.get("gone")).thenThrow(new IllegalArgumentException("unknown"));

        assertThat(adapter.list(TENANT, "connectorInstances")).containsExactly(new BlockReference(ok.toString(), "ERP"));
    }

    @Test
    void webhooksListOnlyEnabledNotDeleted() {
        UUID ok = UUID.randomUUID();
        Instant now = Instant.now();
        when(webhooks.listByTenantId(TENANT)).thenReturn(List.of(
                new NotificationWebhookConfig(ok, TENANT, "Slack", "https://x", "c", true, null, now, now),
                new NotificationWebhookConfig(UUID.randomUUID(), TENANT, "Off", "https://x", "c", false, null, now, now),
                new NotificationWebhookConfig(UUID.randomUUID(), TENANT, "Del", "https://x", "c", true, now, now, now)));

        assertThat(adapter.list(TENANT, "notificationWebhooks")).containsExactly(new BlockReference(ok.toString(), "Slack"));
    }

    @Test
    void dmnTablesListTheLatestDeploymentOfEachKeySortedByKeyWithItsVersionInTheLabel() {
        when(dmnDeployments.findAllLatestDeployments(TENANT)).thenReturn(List.of(
                new DecisionTableDeploymentInfo("scoring", 3), new DecisionTableDeploymentInfo("eligibilite", 1)));

        assertThat(adapter.list(TENANT, "dmnTables")).containsExactly(
                new BlockReference("eligibilite", "eligibilite (v1)"), new BlockReference("scoring", "scoring (v3)"));
    }

    @Test
    void dmnTablesAreReadForTheRequestedTenantOnly() {
        when(dmnDeployments.findAllLatestDeployments("tenant_b")).thenReturn(List.of());

        assertThat(adapter.list("tenant_b", "dmnTables")).isEmpty();
        org.mockito.Mockito.verify(dmnDeployments).findAllLatestDeployments("tenant_b");
        org.mockito.Mockito.verify(dmnDeployments, org.mockito.Mockito.never()).findAllLatestDeployments(TENANT);
    }

    @Test
    void dmnTableExistenceIsCheckedAgainstTheTenantDeployments() {
        when(dmnDeployments.findDeploymentInfo(TENANT, "scoring"))
                .thenReturn(Optional.of(new DecisionTableDeploymentInfo("scoring", 2)));
        when(dmnDeployments.findDeploymentInfo(TENANT, "absente")).thenReturn(Optional.empty());

        assertThat(adapter.status(TENANT, "dmnTables", "scoring")).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "dmnTables", "absente")).isNotEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "dmnTables", " ")).isNotEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status("tenant_b", "dmnTables", "scoring")).isNotEqualTo(ReferenceStatus.ACTIVE);
    }

    @Test
    void existenceIsTenantScopedAndFormChecked() {
        UUID id = UUID.randomUUID();
        when(connectors.findByIdAndTenantId(id, TENANT)).thenReturn(Optional.of(
                new ConnectorInstanceData(id, TENANT, "ERP", "http-rest", true, Map.of())));
        when(connectors.findByIdAndTenantId(any(), org.mockito.ArgumentMatchers.eq("tenant_b"))).thenReturn(Optional.empty());
        when(templates.listByTenantId(TENANT, "facture")).thenReturn(List.of(template("facture", "F", TemplateStatus.ACTIVE)));
        when(templates.listByTenantId(TENANT, "archive")).thenReturn(List.of(template("archive", "A", TemplateStatus.ARCHIVED)));
        var activeType = mock(be.myrmacta.domain.dossier.model.DossierType.class);
        when(activeType.active()).thenReturn(true);
        when(dossierTypes.findByCode(TENANT, "SINISTRE")).thenReturn(Optional.of(activeType));
        // revue M3 : un type inactif ferait échouer la création du dossier enfant à l'exécution
        when(dossierTypes.findByCode(TENANT, "INACTIF")).thenReturn(Optional.of(mock(be.myrmacta.domain.dossier.model.DossierType.class)));
        when(workflows.findByWorkflowKey(TENANT, "claim")).thenReturn(Optional.of(mock(be.myrmacta.domain.workflow.model.WorkflowTypeConfig.class)));

        assertThat(adapter.status(TENANT, "connectorInstances", id.toString())).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status("tenant_b", "connectorInstances", id.toString())).isNotEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "connectorInstances", "pas-un-uuid")).isNotEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "documentTemplates", "facture")).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "documentTemplates", "archive")).isNotEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "dossierTypes", "SINISTRE")).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "dossierTypes", "AUTRE")).isNotEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "dossierTypes", "INACTIF")).isNotEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "workflowTypes", "claim")).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "workflowTypes", " ")).isNotEqualTo(ReferenceStatus.ACTIVE);
    }

    /** TODO §93 D-DRAFT-REF-STATUS — un brouillon accepte une ressource qui existe mais n'est pas encore active. */
    @Test
    void statusDistinguishesActiveInactiveAndMissingResources() {
        UUID enabled = UUID.randomUUID();
        UUID disabled = UUID.randomUUID();
        UUID trigger = UUID.randomUUID();
        UUID unknownType = UUID.randomUUID();
        when(connectors.findByIdAndTenantId(enabled, TENANT)).thenReturn(Optional.of(
                new ConnectorInstanceData(enabled, TENANT, "ERP", "http-rest", true, Map.of())));
        when(connectors.findByIdAndTenantId(disabled, TENANT)).thenReturn(Optional.of(
                new ConnectorInstanceData(disabled, TENANT, "Off", "http-rest", false, Map.of())));
        when(connectors.findByIdAndTenantId(trigger, TENANT)).thenReturn(Optional.of(
                new ConnectorInstanceData(trigger, TENANT, "Trigger", "kafka", false, Map.of())));
        when(connectors.findByIdAndTenantId(unknownType, TENANT)).thenReturn(Optional.of(
                new ConnectorInstanceData(unknownType, TENANT, "Gone", "gone", false, Map.of())));
        when(catalog.get("gone")).thenThrow(new IllegalArgumentException("unknown"));
        when(connectors.findByIdAndTenantId(any(), org.mockito.ArgumentMatchers.eq("tenant_b"))).thenReturn(Optional.empty());

        assertThat(adapter.status(TENANT, "connectorInstances", enabled.toString())).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "connectorInstances", disabled.toString())).isEqualTo(ReferenceStatus.INACTIVE);
        assertThat(adapter.status(TENANT, "connectorInstances", trigger.toString())).isEqualTo(ReferenceStatus.MISSING);
        assertThat(adapter.status(TENANT, "connectorInstances", unknownType.toString())).isEqualTo(ReferenceStatus.MISSING);
        assertThat(adapter.status("tenant_b", "connectorInstances", disabled.toString())).isEqualTo(ReferenceStatus.MISSING);
        assertThat(adapter.status(TENANT, "connectorInstances", "pas-un-uuid")).isEqualTo(ReferenceStatus.MISSING);
    }

    @Test
    void templateStatusIsActiveWithAnActiveVersionInactiveWithOnlyDraftsAndMissingOtherwise() {
        when(templates.listByTenantId(TENANT, "facture")).thenReturn(List.of(
                template("facture", "F", TemplateStatus.DRAFT), template("facture", "F", TemplateStatus.ACTIVE)));
        when(templates.listByTenantId(TENANT, "nouveau")).thenReturn(List.of(template("nouveau", "N", TemplateStatus.DRAFT)));
        // Un modèle seulement archivé est retiré : un brouillon ne doit pas le ressusciter.
        when(templates.listByTenantId(TENANT, "archive")).thenReturn(List.of(template("archive", "A", TemplateStatus.ARCHIVED)));
        when(templates.listByTenantId(TENANT, "absent")).thenReturn(List.of());

        assertThat(adapter.status(TENANT, "documentTemplates", "facture")).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "documentTemplates", "nouveau")).isEqualTo(ReferenceStatus.INACTIVE);
        assertThat(adapter.status(TENANT, "documentTemplates", "archive")).isEqualTo(ReferenceStatus.MISSING);
        assertThat(adapter.status(TENANT, "documentTemplates", "absent")).isEqualTo(ReferenceStatus.MISSING);
        assertThat(adapter.status(TENANT, "documentTemplates", "nouveau")).isNotEqualTo(ReferenceStatus.ACTIVE);
    }

    @Test
    void webhookAndDossierTypeStatusFollowEnabledAndActiveFlags() {
        Instant now = Instant.now();
        UUID on = UUID.randomUUID();
        UUID off = UUID.randomUUID();
        UUID deleted = UUID.randomUUID();
        when(webhooks.findByIdAndTenantId(on, TENANT)).thenReturn(Optional.of(
                new NotificationWebhookConfig(on, TENANT, "Slack", "https://x", "c", true, null, now, now)));
        when(webhooks.findByIdAndTenantId(off, TENANT)).thenReturn(Optional.of(
                new NotificationWebhookConfig(off, TENANT, "Off", "https://x", "c", false, null, now, now)));
        when(webhooks.findByIdAndTenantId(deleted, TENANT)).thenReturn(Optional.of(
                new NotificationWebhookConfig(deleted, TENANT, "Del", "https://x", "c", false, now, now, now)));
        var activeType = mock(be.myrmacta.domain.dossier.model.DossierType.class);
        when(activeType.active()).thenReturn(true);
        when(dossierTypes.findByCode(TENANT, "SINISTRE")).thenReturn(Optional.of(activeType));
        when(dossierTypes.findByCode(TENANT, "INACTIF")).thenReturn(Optional.of(mock(be.myrmacta.domain.dossier.model.DossierType.class)));

        assertThat(adapter.status(TENANT, "notificationWebhooks", on.toString())).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "notificationWebhooks", off.toString())).isEqualTo(ReferenceStatus.INACTIVE);
        assertThat(adapter.status(TENANT, "notificationWebhooks", deleted.toString())).isEqualTo(ReferenceStatus.MISSING);
        assertThat(adapter.status(TENANT, "dossierTypes", "SINISTRE")).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "dossierTypes", "INACTIF")).isEqualTo(ReferenceStatus.INACTIVE);
        assertThat(adapter.status(TENANT, "dossierTypes", "AUTRE")).isEqualTo(ReferenceStatus.MISSING);
        assertThat(adapter.status(TENANT, "dossierTypes", " ")).isEqualTo(ReferenceStatus.MISSING);
    }

    @Test
    void workflowTypesAndDmnTablesHaveNoInactiveState() {
        when(workflows.findByWorkflowKey(TENANT, "claim")).thenReturn(Optional.of(mock(be.myrmacta.domain.workflow.model.WorkflowTypeConfig.class)));
        when(dmnDeployments.findDeploymentInfo(TENANT, "scoring")).thenReturn(Optional.of(new DecisionTableDeploymentInfo("scoring", 1)));

        assertThat(adapter.status(TENANT, "workflowTypes", "claim")).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "workflowTypes", "autre")).isEqualTo(ReferenceStatus.MISSING);
        assertThat(adapter.status(TENANT, "dmnTables", "scoring")).isEqualTo(ReferenceStatus.ACTIVE);
        assertThat(adapter.status(TENANT, "dmnTables", "absente")).isEqualTo(ReferenceStatus.MISSING);
    }

    @Test
    void connectorOperationsAreActiveOnlyWhenTheInstancesActiveContractDeclaresThem() {
        // TODO §158 (D-CONTRACT-EXECUTION)
        java.util.UUID instance = java.util.UUID.randomUUID();
        var draft = new be.myrmacta.domain.connector.contract.ContractDraft(java.util.Map.of(), java.util.List.of(
                new be.myrmacta.domain.connector.contract.ConnectorOperation(
                        "createUser", "POST", "/users", null, null, null, null, null, java.util.Map.of())));
        when(contracts.findActive("tenant_dev", instance)).thenReturn(java.util.Optional.of(
                new be.myrmacta.domain.connector.contract.ConnectorContract(
                        instance, "tenant_dev", 1, true, draft, "h".repeat(64), java.time.Instant.now(), "t")));

        assertThat(adapter.status("tenant_dev", "connectorOperations", instance + "/createUser"))
                .isEqualTo(be.myrmacta.domain.workflow.palette.port.out.ReferenceStatus.ACTIVE);
        assertThat(adapter.status("tenant_dev", "connectorOperations", instance + "/dropTable"))
                .isEqualTo(be.myrmacta.domain.workflow.palette.port.out.ReferenceStatus.MISSING);
        assertThat(adapter.status("tenant_dev", "connectorOperations", java.util.UUID.randomUUID() + "/createUser"))
                .isEqualTo(be.myrmacta.domain.workflow.palette.port.out.ReferenceStatus.MISSING);
        assertThat(adapter.status("tenant_dev", "connectorOperations", "not-a-uuid/createUser"))
                .isEqualTo(be.myrmacta.domain.workflow.palette.port.out.ReferenceStatus.MISSING);
        assertThat(adapter.status("tenant_dev", "connectorOperations", "no-slash"))
                .isEqualTo(be.myrmacta.domain.workflow.palette.port.out.ReferenceStatus.MISSING);
    }
}

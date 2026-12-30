package be.myrmacta.domain.promotion.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.connector.model.ConnectorDefinition;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.in.ManageConnectorInstanceUseCase;
import be.myrmacta.domain.connector.port.in.ManageConnectorInstanceUseCase.UpdateCommand;
import be.myrmacta.domain.connector.port.out.ConnectorCatalog;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.deadline.port.in.ManageDeadlineUseCase;
import be.myrmacta.domain.deadline.port.out.TenantCalendarRepository;
import be.myrmacta.domain.document.port.in.CreateDocumentTemplateUseCase;
import be.myrmacta.domain.document.port.out.DocumentTemplateRepository;
import be.myrmacta.domain.document.port.out.TemplateSyntaxChecker;
import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.model.FieldType;
import be.myrmacta.domain.dossier.port.in.CheckDossierTypeSchemaCompatibilityUseCase;
import be.myrmacta.domain.dossier.port.in.CreateDossierTypeUseCase;
import be.myrmacta.domain.dossier.port.in.UpdateDossierTypeUseCase;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.mailroom.port.in.ManageReplyWorkflowUseCase;
import be.myrmacta.domain.parcours.port.in.ManageParcoursUseCase;
import be.myrmacta.domain.parcours.port.out.ParcoursRepository;
import be.myrmacta.domain.promotion.artifact.AdditionalArtifacts;
import be.myrmacta.domain.promotion.artifact.DocumentTemplateArtifacts;
import be.myrmacta.domain.promotion.artifact.GroupReferenceCheck;
import be.myrmacta.domain.promotion.artifact.ParcoursArtifacts;
import be.myrmacta.domain.promotion.artifact.PromotionSupport;
import be.myrmacta.domain.promotion.artifact.TypeSettingsArtifacts;
import be.myrmacta.domain.promotion.artifact.UserGroupArtifacts;
import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.ConfigImportRecord;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.ImportOutcome;
import be.myrmacta.domain.promotion.model.ImportPlan;
import be.myrmacta.domain.promotion.model.ImportReport;
import be.myrmacta.domain.promotion.model.InvalidBundleException;
import be.myrmacta.domain.promotion.model.ReportEntry;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.ConnectorDoc;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.DossierTypeDoc;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.TaskQuestionSchemaDoc;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.UserGroupDoc;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs.WorkflowConfigDoc;
import be.myrmacta.domain.promotion.port.in.ImportConfigurationUseCase.Channel;
import be.myrmacta.domain.promotion.port.out.ConfigImportLogRepository;
import be.myrmacta.domain.promotion.port.out.GroupReferenceExtractor;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.domain.workflow.model.Provenance;
import be.myrmacta.domain.workflow.model.StatusOutcome;
import be.myrmacta.domain.workflow.model.TaskQuestionSchema;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import be.myrmacta.domain.workflow.model.WorkflowTypeConfig;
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
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Issue #191 — mutants de l'import qui survivent aux tests déjà en place : un secret, un conflit ou un artefact bloqué
 * ne s'applique pas, et le rapport dit exactement ce qui a été fait.
 */
class ImportConfigurationUseCaseImplTest {

    private static final String TENANT = "tenant_dev";
    private static final AccessContext.User ADMIN = AccessContext.user("alice", Set.of("TENANT_ADMIN"));
    private static final AccessContext.User SERVICE = AccessContext.user("svc", Set.of("API_SERVICE"));
    private static final AccessContext.User VIEWER = AccessContext.user("bob", Set.of("DOSSIER_VIEWER"));
    private static final JsonArtifactCodec CODEC = new JsonArtifactCodec();
    private static final Instant NOW = Instant.parse("2026-10-01T10:00:00Z");
    private static final List<FieldDefinition> SCHEMA_FIELDS =
            List.of(new FieldDefinition("reponse", "Réponse", FieldType.STRING, false, null, null, null, false));
    private static final WorkflowConfigDoc WF = new WorkflowConfigDoc("wf", "Flow",
            List.of(new WorkflowStatusDefinition("S", "S", true, StatusOutcome.NONE)),
            List.of(DossierStatus.OUVERT), null, List.of());

    private DossierTypeRepository types;
    private UpdateDossierTypeUseCase updateType;
    private CheckDossierTypeSchemaCompatibilityUseCase compat;
    private TaskQuestionSchemaRepository schemas;
    private ConnectorInstanceRepository connectors;
    private ManageConnectorInstanceUseCase manageConnector;
    private ConnectorDefinition definition;
    private ConnectorCatalog catalog;
    private DmnDeploymentPort dmnDeployment;
    private WorkflowDeploymentPort workflowDeployment;
    private WorkflowTypeConfigRepository workflowConfigs;
    private SaveWorkflowTypeConfigUseCase saveWorkflowConfig;
    private ProposeDraftUseCase propose;
    private ConfigImportLogRepository journal;
    private ImportConfigurationUseCaseImpl useCase;

    @BeforeEach
    void setUp() {
        types = mock(DossierTypeRepository.class);
        CreateDossierTypeUseCase createType = mock(CreateDossierTypeUseCase.class);
        updateType = mock(UpdateDossierTypeUseCase.class);
        compat = mock(CheckDossierTypeSchemaCompatibilityUseCase.class);
        schemas = mock(TaskQuestionSchemaRepository.class);
        SaveTaskQuestionSchemaUseCase saveSchema = mock(SaveTaskQuestionSchemaUseCase.class);
        connectors = mock(ConnectorInstanceRepository.class);
        manageConnector = mock(ManageConnectorInstanceUseCase.class);
        catalog = mock(ConnectorCatalog.class);
        definition = mock(ConnectorDefinition.class);
        when(catalog.get(any())).thenReturn(definition);
        when(catalog.isPasswordField(any(), any())).thenReturn(false);
        when(catalog.isPasswordField("http", "token")).thenReturn(true);
        dmnDeployment = mock(DmnDeploymentPort.class);
        workflowDeployment = mock(WorkflowDeploymentPort.class);
        BpmnParserPort bpmnParser = mock(BpmnParserPort.class);
        workflowConfigs = mock(WorkflowTypeConfigRepository.class);
        saveWorkflowConfig = mock(SaveWorkflowTypeConfigUseCase.class);
        propose = mock(ProposeDraftUseCase.class);
        journal = mock(ConfigImportLogRepository.class);
        when(journal.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(connectors.listByTenantId(TENANT)).thenReturn(List.of());
        when(types.findByCode(any(), any())).thenReturn(Optional.empty());
        when(schemas.findByKey(any(), any())).thenReturn(Optional.empty());
        when(workflowConfigs.findByWorkflowKey(any(), any())).thenReturn(Optional.empty());
        when(dmnDeployment.findDeployedXml(any(), any())).thenReturn(Optional.empty());
        when(workflowDeployment.findDeployedXml(any(), any())).thenReturn(Optional.empty());
        when(bpmnParser.extractReferencedDecisionKeys(any())).thenReturn(Set.of());
        when(propose.validateBpmn(any(), any(), any(), any())).thenReturn(List.of());
        UserGroupsUseCase userGroups = mock(UserGroupsUseCase.class);
        when(userGroups.list()).thenReturn(List.of());
        GroupReferenceExtractor groupRefs = mock(GroupReferenceExtractor.class);
        when(groupRefs.fromBpmn(any())).thenReturn(Set.of());
        when(groupRefs.fromDmn(any())).thenReturn(Set.of());
        DocumentTemplateRepository templateRepo = mock(DocumentTemplateRepository.class);
        when(templateRepo.listByTenantId(any(), any())).thenReturn(List.of());
        when(templateRepo.findActiveByTemplateKeysIn(any(), any())).thenReturn(List.of());
        var notifications = mock(be.myrmacta.domain.notification.template.port.out.NotificationTemplateRepository.class);
        when(notifications.pageByTenantId(any(), any(), any()))
                .thenReturn(be.myrmacta.domain.shared.PageResult.of(List.of(), 0, 100, 0));
        TenantCalendarRepository calendars = mock(TenantCalendarRepository.class);
        when(calendars.find(any())).thenReturn(Optional.empty());
        useCase = new ImportConfigurationUseCaseImpl(TENANT, Clock.fixed(NOW, ZoneOffset.UTC), new TenantAdminGuard(), CODEC,
                types, createType, updateType, compat, schemas, saveSchema, connectors, manageConnector, catalog, dmnDeployment,
                mock(DmnParserPort.class), workflowDeployment, bpmnParser, workflowConfigs, saveWorkflowConfig, propose, journal,
                new AdditionalArtifacts(new UserGroupArtifacts(userGroups, CODEC), new GroupReferenceCheck(groupRefs),
                        new TypeSettingsArtifacts(TENANT, CODEC, types, workflowConfigs, mock(ManageReplyWorkflowUseCase.class),
                                mock(ManageDeadlineUseCase.class), calendars),
                        new DocumentTemplateArtifacts(TENANT, CODEC, templateRepo, mock(CreateDocumentTemplateUseCase.class),
                                mock(TemplateSyntaxChecker.class), 1000),
                        new ParcoursArtifacts(TENANT, CODEC, mock(ParcoursRepository.class), mock(ManageParcoursUseCase.class),
                                workflowDeployment, expression -> new be.myrmacta.domain.parcours.model.RequestNode.Obj(java.util.List.of())),
                        new be.myrmacta.domain.promotion.artifact.NotificationTemplateArtifacts(TENANT, CODEC, notifications,
                                mock(be.myrmacta.domain.notification.template.port.in.CreateNotificationTemplateUseCase.class),
                                mock(be.myrmacta.domain.notification.template.port.out.NotificationTemplateChecker.class),
                                be.myrmacta.domain.notification.template.model.NotificationTemplateLimits.DEFAULTS),
                        emptyUi()),
                (actor, label) -> new be.myrmacta.domain.promotion.model.ConfigurationBundle(1, java.time.Instant.now(), "", "", List.of()));
    }

    /** TODO §196 — import/promotion : un connecteur http-rest à authHeaderValue sans baseUrl bloque le plan, sans répéter la valeur. */
    @Test
    void anHttpRestConnectorWithAuthHeaderValueButNoBaseUrlBlocksThePlan() {
        be.myrmacta.infrastructure.connector.builtin.HttpRestConnector httpRest =
                new be.myrmacta.infrastructure.connector.builtin.HttpRestConnector(
                        new be.myrmacta.infrastructure.connector.mapping.SimpleJsonPathMapper(),
                        new be.myrmacta.infrastructure.notification.OutboundUrlGuard(false,
                                host -> new java.net.InetAddress[] {java.net.InetAddress.getByName("93.184.216.34")}),
                        tools.jackson.databind.json.JsonMapper.builder().build(),
                        new be.myrmacta.infrastructure.config.ConnectorProperties(null, null, null, null, null, null));
        when(catalog.get("http-rest")).thenReturn(httpRest);

        var planned = bundle(2, "recette", connector("SIRH", "http-rest",
                Map.of("webhookEnabled", false, "authHeaderValue", "Bearer plan-secret-42"), List.of("authHeaderValue")));
        var entry = useCase.plan(ADMIN, planned, Map.of()).entries().getFirst();

        assertThat(entry.action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(entry.reason()).contains("baseUrl");
        assertThat(entry.reason()).doesNotContain("plan-secret-42");

        // Avec baseUrl (le paramètre du bundle), le même connecteur passe.
        var fixed = bundle(2, "recette", connector("SIRH", "http-rest",
                Map.of("webhookEnabled", false, "baseUrl", "https://api.example.test"), List.of("authHeaderValue")));
        assertThat(useCase.plan(ADMIN, fixed, Map.of()).entries().getFirst().action()).isEqualTo(PlanAction.CREATE);
    }

    @Test
    void aRealSecretInAConnectorFileIsRefused_aBlankOneIsNot() {
        var secret = bundle(2, "recette", connector("SIRH", "http", Map.of("password", "s3cret"), List.of("password")));
        assertThatThrownBy(() -> useCase.plan(ADMIN, secret, Map.of()))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("secret")
                .hasMessageContaining("password");

        var token = bundle(2, "recette", connector("SIRH", "http", Map.of("token", "abc"), List.of("token")));
        assertThatThrownBy(() -> useCase.plan(ADMIN, token, Map.of()))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("token");

        var blank = bundle(2, "recette", connector("SIRH", "http", Map.of("password", "   ", "baseUrl", "https://example.test"),
                List.of("password")));
        assertThatCode(() -> useCase.plan(ADMIN, blank, Map.of())).doesNotThrowAnyException();
        assertThat(useCase.plan(ADMIN, blank, Map.of()).entries().getFirst().action()).isEqualTo(PlanAction.CREATE);
    }

    @Test
    void anUnreadableConnectorAndAChecksumThatDoesNotMatchAreRefusedBeforeAnyWrite() {
        var broken = bundle(2, "recette", new BundleEntry(ArtifactType.CONNECTOR_INSTANCE, "sirh", "{".getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> useCase.plan(ADMIN, broken, Map.of()))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("unreadable");

        var planned = bundle(2, "recette", type("T1", "Libellé"));
        assertThatThrownBy(() -> useCase.apply(ADMIN, planned, Map.of(), Map.of(), "pas-la-bonne-empreinte", Channel.ADMIN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("planned");
        verify(manageConnector, never()).create(any(), any());
    }

    @Test
    void secretsThroughMcpAreRefused_andOnlyAnAdminOrTheApiServiceReadsTheJournal() {
        var planned = bundle(2, "recette", type("T1", "Libellé"));
        assertThatThrownBy(() -> useCase.apply(ADMIN, planned, Map.of("SIRH", Map.of("password", "x")), Map.of(), null, Channel.MCP))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MCP");

        ConfigImportRecord row = new ConfigImportRecord(UUID.randomUUID(), TENANT, "alice", NOW, "ADMIN", "abc", 2, "recette",
                1, 0, 0, 0, "{}");
        when(journal.findRecent(TENANT, 10)).thenReturn(List.of(row));
        when(journal.findRecent(TENANT, 1)).thenReturn(List.of(row));
        when(journal.findRecent(TENANT, 200)).thenReturn(List.of(row));

        assertThat(useCase.recentImports(ADMIN, 10)).containsExactly(row);
        assertThat(useCase.recentImports(SERVICE, 10)).containsExactly(row);
        assertThatThrownBy(() -> useCase.recentImports(VIEWER, 10)).isInstanceOf(AccessDeniedException.class);
        useCase.recentImports(ADMIN, 0);
        useCase.recentImports(ADMIN, 201);
        verify(journal).findRecent(TENANT, 1);
        verify(journal).findRecent(TENANT, 200);
    }

    @Test
    void aCompatibleTypeChangeIsAnUpdate_andTheReportSaysUpdated() {
        when(types.findByCode(TENANT, "T1")).thenReturn(Optional.of(new DossierType(UUID.randomUUID(), TENANT, "T1", "Old", "wf",
                true, false, List.of(), null, false, null, "t", "t")));
        when(compat.check(any())).thenReturn(new CheckDossierTypeSchemaCompatibilityUseCase.Result(0, List.of()));
        var planned = bundle(2, "recette", type("T1", "New"));

        assertThat(useCase.plan(ADMIN, planned, Map.of()).entries().getFirst().action()).isEqualTo(PlanAction.UPDATE);
        var report = useCase.apply(ADMIN, planned, Map.of(), Map.of(), null, Channel.ADMIN);

        assertThat(report.entries().getFirst().outcome()).isEqualTo(ImportOutcome.APPLIED);
        assertThat(report.entries().getFirst().message()).isEqualTo("updated");
        verify(updateType).update(any(), eq(ADMIN));
    }

    @Test
    void aSchemaFileMustMatchItsKey_andAnExistingSchemaIsUnchangedOrUpdated() {
        var forged = bundle(2, "recette", json(ArtifactType.TASK_QUESTION_SCHEMA, "autre", schema("avis", "Avis")));
        assertThatThrownBy(() -> useCase.plan(ADMIN, forged, Map.of()))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("agree");

        when(schemas.findByKey(TENANT, "avis")).thenReturn(Optional.of(
                new TaskQuestionSchema(UUID.randomUUID(), TENANT, "avis", "Avis", SCHEMA_FIELDS, "ada", "ada")));
        var same = bundle(2, "recette", json(ArtifactType.TASK_QUESTION_SCHEMA, "avis", schema("avis", "Avis")));
        assertThat(useCase.plan(ADMIN, same, Map.of()).entries().getFirst().action()).isEqualTo(PlanAction.UNCHANGED);

        var changed = bundle(2, "recette", json(ArtifactType.TASK_QUESTION_SCHEMA, "avis", schema("avis", "Autre")));
        assertThat(useCase.plan(ADMIN, changed, Map.of()).entries().getFirst().action()).isEqualTo(PlanAction.UPDATE);
        assertThat(useCase.apply(ADMIN, changed, Map.of(), Map.of(), null, Channel.ADMIN).entries().getFirst().message())
                .isEqualTo("updated");

        when(schemas.findByKey(TENANT, "neuf")).thenReturn(Optional.empty());
        var created = bundle(2, "recette", json(ArtifactType.TASK_QUESTION_SCHEMA, "neuf", schema("neuf", "Neuf")));
        assertThat(useCase.apply(ADMIN, created, Map.of(), Map.of(), null, Channel.ADMIN).entries().getFirst().message())
                .isEqualTo("created");
    }

    @Test
    void connectorIdentityIsMatchedByName_aDifferentTypeConflicts_andAnAddressIsOnlyAnAddress() {
        UUID alpha = UUID.randomUUID();
        UUID beta = UUID.randomUUID();
        when(connectors.listByTenantId(TENANT)).thenReturn(List.of(
                instance(alpha, "Alpha", "http", false, Map.of("timeout", 1)),
                instance(beta, "Beta", "http", true, Map.of("timeout", 1, "baseUrl", "https://old.example"))));

        var renamed = bundle(2, "recette", connector("Beta", "http", Map.of("timeout", 2, "baseUrl", "https://old.example"), List.of()));
        ImportPlan plan = useCase.plan(ADMIN, renamed, Map.of());
        assertThat(plan.entries().getFirst().action()).isEqualTo(PlanAction.UPDATE);
        assertThat(plan.entries().getFirst().reason()).doesNotContain("WARNING").doesNotContain("ENABLED");

        useCase.apply(ADMIN, renamed, Map.of(), Map.of(), null, Channel.ADMIN);
        ArgumentCaptor<UpdateCommand> update = ArgumentCaptor.forClass(UpdateCommand.class);
        verify(manageConnector).update(update.capture(), eq(ADMIN));
        assertThat(update.getValue().id()).isEqualTo(beta);

        var otherType = bundle(2, "recette", connector("Beta", "smtp", Map.of("timeout", 1), List.of()));
        assertThat(useCase.plan(ADMIN, otherType, Map.of()).entries().getFirst().action()).isEqualTo(PlanAction.CONFLICT);
        assertThat(useCase.plan(ADMIN, otherType, Map.of()).entries().getFirst().reason()).contains("another type");
        useCase.apply(ADMIN, otherType, Map.of(), Map.of(), null, Channel.ADMIN);
        verify(manageConnector, never()).create(any(), any());

        assertAddress("baseUrl", "https://new.example", true);
        assertAddress("baseUri", "urn:example", true);
        assertAddress("smtpHost", "mail.example", true);
        assertAddress("callbackEndpoint", "/hook", true);
        assertAddress("note", "http://example.test/a", true);
        assertAddress("note", "https://example.test/a", true);
        assertAddress("note", "bonjour", false);
        assertAddress("port", 443, false);
    }

    @Test
    void providedSecretsAreValidatedWithTheConfiguration_andARefusedCreateIsBlockedNotApplied() {
        doAnswer(inv -> {
            Map<String, Object> config = inv.getArgument(0);
            if (!"s3cret".equals(config.get("password"))) {
                throw new IllegalArgumentException("password required");
            }
            return null;
        }).when(definition).validate(any());
        var entry = connector("SIRH", "http", Map.of("baseUrl", "https://example.test"), List.of("password", "token"));
        var planned = bundle(2, "recette", entry);
        // Sans secret fourni au plan, chaque champ secret est manquant. Un filtre toujours vrai y est
        // équivalent : apply() ne relit pas cette liste, il réinjecte les secrets par leur nom.
        assertThat(useCase.plan(ADMIN, planned, Map.of()).entries().getFirst().secretsRequired())
                .containsExactly("password", "token");

        var withSecrets = useCase.apply(ADMIN, planned, Map.of("SIRH", Map.of("password", "s3cret")), Map.of(), null, Channel.ADMIN);
        assertThat(withSecrets.entries().getFirst().outcome()).isEqualTo(ImportOutcome.APPLIED);
        assertThat(withSecrets.entries().getFirst().message()).isEqualTo("created disabled — review its endpoints, then enable it");
        verify(manageConnector).create(org.mockito.ArgumentMatchers.argThat(command ->
                !command.enabled() && command.config().get("password").equals("s3cret")), eq(ADMIN));

        doThrow(new IllegalArgumentException("endpoint refused")).when(definition).validate(any());
        var refused = useCase.plan(ADMIN, planned, Map.of());
        assertThat(refused.entries().getFirst().action()).isEqualTo(PlanAction.BLOCKED);
        assertThat(refused.entries().getFirst().reason()).contains("endpoint refused");
        assertThat(useCase.apply(ADMIN, planned, Map.of(), Map.of(), null, Channel.ADMIN).entries().getFirst().outcome())
                .isEqualTo(ImportOutcome.SKIPPED);
    }

    @Test
    void aConnectorReferencedByNameBecomesThatInstance_andTwoOfTheSameNameAreNeverGuessed() {
        UUID beta = UUID.randomUUID();
        when(connectors.listByTenantId(TENANT)).thenReturn(List.of(
                instance(UUID.randomUUID(), "Alpha", "http", false, Map.of()),
                instance(beta, "Beta", "http", false, Map.of())));
        when(workflowConfigs.findByWorkflowKey(TENANT, "wf")).thenReturn(Optional.of(storedWorkflow("wf", "Flow")));
        String xml = "<process flowable:connectorInstanceId=\"{{connector:Beta}}\"/>";
        var planned = bundle(3, "recette", new BundleEntry(ArtifactType.BPMN, "wf", xml.getBytes(StandardCharsets.UTF_8)));

        assertThat(useCase.plan(ADMIN, planned, Map.of()).find(ArtifactType.BPMN, "wf").orElseThrow().action())
                .isEqualTo(PlanAction.CREATE);
        verify(propose).validateBpmn(eq(ADMIN), eq("wf"), eq(xml.replace("{{connector:Beta}}", beta.toString())), any());

        when(connectors.listByTenantId(TENANT)).thenReturn(List.of(
                instance(UUID.randomUUID(), "Beta", "http", false, Map.of()),
                instance(UUID.randomUUID(), "Beta", "http", false, Map.of())));
        assertThat(useCase.plan(ADMIN, planned, Map.of()).find(ArtifactType.BPMN, "wf").orElseThrow().reason())
                .contains("2 connectors")
                .contains("Beta");
    }

    @Test
    void dmnAndBpmnReportWhatWasSaved_andAValidationFailureStaysBlocked() {
        var dmn = bundle(2, "recette", new BundleEntry(ArtifactType.DMN, "grid", "<definitions/>".getBytes(StandardCharsets.UTF_8)));
        useCase.apply(ADMIN, dmn, Map.of(), Map.of(), null, Channel.ADMIN);
        ArgumentCaptor<String> note = ArgumentCaptor.forClass(String.class);
        verify(propose).proposeDmn(eq(ADMIN), eq(Provenance.IMPORT), eq("grid"), eq("<definitions/>"), note.capture(), eq(false));
        assertThat(note.getValue()).isEqualTo("Import du bundle " + dmn.sha256().substring(0, 8) + " (recette)");

        var unlabeled = bundle(2, "   ", new BundleEntry(ArtifactType.DMN, "grid", "<definitions/>".getBytes(StandardCharsets.UTF_8)));
        useCase.apply(ADMIN, unlabeled, Map.of(), Map.of(), null, Channel.ADMIN);
        ArgumentCaptor<String> blank = ArgumentCaptor.forClass(String.class);
        verify(propose, org.mockito.Mockito.times(2)).proposeDmn(any(), any(), any(), any(), blank.capture(), eq(false));
        assertThat(blank.getAllValues().get(1)).isEqualTo("Import du bundle " + unlabeled.sha256().substring(0, 8));
        assertThat(blank.getAllValues().get(1)).doesNotContain("()");

        doThrow(new IllegalArgumentException("E".repeat(400))).when(propose).validateDmn(any(), any(), any());
        assertThat(useCase.plan(ADMIN, dmn, Map.of()).entries().getFirst().reason()).isEqualTo("E".repeat(400));
        doThrow(new IllegalArgumentException("E".repeat(401))).when(propose).validateDmn(any(), any(), any());
        assertThat(useCase.plan(ADMIN, dmn, Map.of()).entries().getFirst().reason()).isEqualTo("E".repeat(400) + "…");
        assertThat(useCase.apply(ADMIN, dmn, Map.of(), Map.of(), null, Channel.ADMIN).entries().getFirst().outcome())
                .isEqualTo(ImportOutcome.SKIPPED);

        when(workflowConfigs.findByWorkflowKey(TENANT, "wf")).thenReturn(Optional.of(storedWorkflow("wf", "Flow")));
        byte[] deployed = "<a/>\n".getBytes(StandardCharsets.UTF_8);
        when(workflowDeployment.findDeployedXml(TENANT, "wf")).thenReturn(Optional.of(deployed));
        var different = bundle(2, "recette", bpmn("wf", "<b/>\n"));
        assertThat(useCase.plan(ADMIN, different, Map.of()).find(ArtifactType.BPMN, "wf").orElseThrow().action())
                .isEqualTo(PlanAction.UPDATE);
        var sameLines = bundle(2, "recette", bpmn("wf", "<a/>\r\n"));
        assertThat(useCase.plan(ADMIN, sameLines, Map.of()).find(ArtifactType.BPMN, "wf").orElseThrow().action())
                .isEqualTo(PlanAction.UNCHANGED);

        when(workflowDeployment.findDeployedXml(TENANT, "wf")).thenReturn(Optional.empty());
        var alone = bundle(2, "recette", bpmn("wf", "<a/>"));
        assertThat(line(useCase.apply(ADMIN, alone, Map.of(), Map.of(), null, Channel.ADMIN), ArtifactType.BPMN, "wf").message())
                .isEqualTo("draft saved — publish it from 'Brouillons à publier'");
        var joined = bundle(2, "recette", bpmn("wf", "<a/>"), json(ArtifactType.WORKFLOW_CONFIG, "wf", WF));
        assertThat(line(useCase.apply(ADMIN, joined, Map.of(), Map.of(), null, Channel.ADMIN), ArtifactType.BPMN, "wf").message())
                .isEqualTo("draft saved with its workflow configuration — publish it from 'Brouillons à publier'");
    }

    @Test
    void aWorkflowConfigurationFollowsItsFile_andMcpAppliesItOnlyWhenJoinedToTheDraft() {
        var forged = bundle(2, "recette", json(ArtifactType.WORKFLOW_CONFIG, "autre", WF));
        assertThatThrownBy(() -> useCase.plan(ADMIN, forged, Map.of()))
                .isInstanceOf(InvalidBundleException.class)
                .hasMessageContaining("agree");

        UUID existingId = UUID.randomUUID();
        when(workflowConfigs.findByWorkflowKey(TENANT, "wf")).thenReturn(Optional.of(new WorkflowTypeConfig(existingId, TENANT, "wf",
                "Flow", WF.statusDefinitions(), WF.allowedDossierStatuses(), null, List.of(), "ada", "ada")));
        var same = bundle(2, "recette", json(ArtifactType.WORKFLOW_CONFIG, "wf", WF));
        assertThat(useCase.plan(ADMIN, same, Map.of()).entries().getFirst().action()).isEqualTo(PlanAction.UNCHANGED);

        WorkflowConfigDoc renamed = new WorkflowConfigDoc("wf", "Autre", WF.statusDefinitions(), WF.allowedDossierStatuses(),
                null, List.of());
        var changed = bundle(2, "recette", json(ArtifactType.WORKFLOW_CONFIG, "wf", renamed));
        assertThat(useCase.plan(ADMIN, changed, Map.of()).entries().getFirst().action()).isEqualTo(PlanAction.UPDATE);
        var updated = useCase.apply(ADMIN, changed, Map.of(), Map.of(), null, Channel.ADMIN);
        assertThat(updated.entries().getFirst().message()).isEqualTo("updated");
        ArgumentCaptor<WorkflowTypeConfig> written = ArgumentCaptor.forClass(WorkflowTypeConfig.class);
        verify(saveWorkflowConfig).update(written.capture(), eq(ADMIN));
        assertThat(written.getValue().id()).isEqualTo(existingId);
        assertThat(written.getValue().createdBy()).isEqualTo("ada");
        assertThat(written.getValue().updatedBy()).isEqualTo("alice");
        assertThat(written.getValue().label()).isEqualTo("Autre");

        when(workflowConfigs.findByWorkflowKey(TENANT, "wf")).thenReturn(Optional.empty());
        var created = bundle(2, "recette", json(ArtifactType.WORKFLOW_CONFIG, "wf", WF));
        assertThat(useCase.apply(ADMIN, created, Map.of(), Map.of(), null, Channel.ADMIN).entries().getFirst().message())
                .isEqualTo("created");
        ArgumentCaptor<WorkflowTypeConfig> fresh = ArgumentCaptor.forClass(WorkflowTypeConfig.class);
        verify(saveWorkflowConfig).create(fresh.capture(), eq(ADMIN));
        assertThat(fresh.getValue().tenantId()).isEqualTo(TENANT);
        assertThat(fresh.getValue().workflowKey()).isEqualTo("wf");
        assertThat(fresh.getValue().label()).isEqualTo("Flow");

        var throughMcp = useCase.apply(ADMIN, created, Map.of(), Map.of(), null, Channel.MCP);
        assertThat(throughMcp.entries().getFirst().outcome()).isEqualTo(ImportOutcome.SKIPPED);
        assertThat(throughMcp.entries().getFirst().message()).contains("not applied through MCP");

        var withDraft = bundle(2, "recette", bpmn("wf", "<a/>"), json(ArtifactType.WORKFLOW_CONFIG, "wf", WF));
        var mcp = useCase.apply(ADMIN, withDraft, Map.of(), Map.of(), null, Channel.MCP);
        assertThat(line(mcp, ArtifactType.WORKFLOW_CONFIG, "wf").outcome()).isEqualTo(ImportOutcome.APPLIED);
        assertThat(line(mcp, ArtifactType.WORKFLOW_CONFIG, "wf").message()).startsWith(PromotionSupport.JOINED_TO_DRAFT);
    }

    @Test
    void groupsAreAppliedBeforeTheCalendar_andAJournalFailureIsLoggedWithoutCancellingTheImport() {
        var ordered = bundle(2, "recette",
                new BundleEntry(ArtifactType.CALENDAR, "tenant", CODEC.encode(
                        new be.myrmacta.domain.promotion.model.doc.ConfigDocs.CalendarDoc("UTC", "SATURDAY_SUNDAY", null, List.of(), List.of()))),
                json(ArtifactType.USER_GROUP, "RH", new UserGroupDoc("RH", "Ressources", null)));
        assertThat(useCase.plan(ADMIN, ordered, Map.of()).entries()).extracting(e -> e.type())
                .containsExactly(ArtifactType.USER_GROUP, ArtifactType.CALENDAR);

        Logger jul = Logger.getLogger(ImportConfigurationUseCaseImpl.class.getName());
        Level previous = jul.getLevel();
        jul.setLevel(Level.ALL);
        List<String> logged = new java.util.ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                logged.add(record.getMessage());
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        handler.setLevel(Level.ALL);
        jul.addHandler(handler);
        try {
            when(journal.save(any())).thenThrow(new IllegalStateException("db down"));
            var report = useCase.apply(ADMIN, ordered, Map.of(), Map.of(), null, Channel.ADMIN);
            assertThat(report.count(ImportOutcome.FAILED)).isZero();
            assertThat(logged).anyMatch(message -> message.contains("NOT journaled") && message.contains(ordered.sha256()));
        } finally {
            jul.removeHandler(handler);
            jul.setLevel(previous);
        }
    }

    private static ReportEntry line(ImportReport report, ArtifactType type, String key) {
        return report.entries().stream().filter(entry -> entry.type() == type && entry.key().equals(key)).findFirst().orElseThrow();
    }

    private void assertAddress(String key, Object value, boolean warns) {
        when(connectors.listByTenantId(TENANT)).thenReturn(List.of(
                instance(UUID.randomUUID(), "Beta", "http", true, Map.of("timeout", 1))));
        Map<String, Object> config = new java.util.LinkedHashMap<>();
        config.put("timeout", 1);
        config.put(key, value);
        var planned = bundle(2, "recette", connector("Beta", "http", config, List.of()));
        String reason = useCase.plan(ADMIN, planned, Map.of()).entries().getFirst().reason();
        if (warns) {
            assertThat(reason).as(key + "=" + value).contains("WARNING").contains("ENABLED");
        } else {
            assertThat(reason).as(key + "=" + value).doesNotContain("WARNING");
        }
    }

    private static ConnectorInstanceData instance(UUID id, String name, String type, boolean enabled, Map<String, Object> config) {
        return new ConnectorInstanceData(id, TENANT, name, type, enabled, config);
    }

    private static WorkflowTypeConfig storedWorkflow(String key, String label) {
        return new WorkflowTypeConfig(UUID.randomUUID(), TENANT, key, label, WF.statusDefinitions(), WF.allowedDossierStatuses(),
                null, List.of(), "t", "t");
    }

    private static BundleEntry connector(String name, String type, Map<String, Object> config, List<String> secrets) {
        return json(ArtifactType.CONNECTOR_INSTANCE, name.toLowerCase(java.util.Locale.ROOT),
                new ConnectorDoc(name, type, false, config, secrets));
    }

    private static TaskQuestionSchemaDoc schema(String key, String label) {
        return new TaskQuestionSchemaDoc(key, label, SCHEMA_FIELDS);
    }

    private static BundleEntry type(String code, String label) {
        return json(ArtifactType.DOSSIER_TYPE, code, new DossierTypeDoc(code, label, "wf", true, false, List.of(), null, false, null, List.of()));
    }

    private static BundleEntry bpmn(String key, String xml) {
        return new BundleEntry(ArtifactType.BPMN, key, xml.getBytes(StandardCharsets.UTF_8));
    }

    private static BundleEntry json(ArtifactType type, String key, Object doc) {
        return new BundleEntry(type, key, CODEC.encode(doc));
    }

    private static ConfigurationBundle bundle(int format, String label, BundleEntry... entries) {
        return new ConfigurationBundle(format, Instant.parse("2026-10-01T09:00:00Z"), label, "t", List.of(entries));
    }

    /** L'interface applicative a son propre test ({@code UiAppArtifactsTest}) : ici aucune interface, aucun validateur. */
    private static be.myrmacta.domain.promotion.artifact.UiAppArtifacts emptyUi() {
        var repository = mock(be.myrmacta.domain.promotion.port.out.UiAppRepository.class);
        org.mockito.Mockito.when(repository.find(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString())).thenReturn(java.util.Optional.empty());
        org.mockito.Mockito.when(repository.usageExcluding(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(new be.myrmacta.domain.promotion.port.out.UiAppRepository.Usage(0, 0));
        return new be.myrmacta.domain.promotion.artifact.UiAppArtifacts("t1", new be.myrmacta.infrastructure.promotion.JsonArtifactCodec(),
                repository, f -> be.myrmacta.domain.promotion.port.out.UiValidator.Result.unavailable(), java.time.Instant::now);
    }
}

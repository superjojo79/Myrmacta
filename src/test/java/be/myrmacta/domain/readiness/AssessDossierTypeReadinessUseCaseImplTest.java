package be.myrmacta.domain.readiness;

import static be.myrmacta.domain.readiness.model.ReadinessCheck.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.connector.model.ConnectorDefinition;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.out.ConnectorCatalog;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.deadline.model.CalendarEntry;
import be.myrmacta.domain.deadline.port.out.TenantCalendarRepository;
import be.myrmacta.domain.document.model.DocumentTemplate;
import be.myrmacta.domain.document.model.TemplateStatus;
import be.myrmacta.domain.document.port.out.DocumentTemplateRepository;
import be.myrmacta.domain.document.port.out.TemplateFieldReferences;
import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.dossier.model.DossierPermission;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.DossierTypeAclEntry;
import be.myrmacta.domain.dossier.model.DossierTypeGroupAclEntry;
import be.myrmacta.domain.dossier.port.out.DossierTypeAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeGroupAclRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.notification.template.model.NotificationTemplate;
import be.myrmacta.domain.notification.template.port.out.NotificationTemplateRepository;
import be.myrmacta.domain.readiness.model.ReadinessCheck;
import be.myrmacta.domain.readiness.model.ReadinessFinding;
import be.myrmacta.domain.readiness.model.ReadinessReport;
import be.myrmacta.domain.readiness.usecase.AssessDossierTypeReadinessUseCaseImpl;
import be.myrmacta.domain.reporting.model.TenantSlaSettings;
import be.myrmacta.domain.reporting.port.out.TenantSlaSettingsRepository;
import be.myrmacta.domain.user.model.UserGroup;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import be.myrmacta.domain.workflow.model.BpmnDraft;
import be.myrmacta.domain.workflow.model.DecisionTableDeploymentInfo;
import be.myrmacta.domain.workflow.model.DmnDraft;
import be.myrmacta.domain.workflow.model.ProcessActivity;
import be.myrmacta.domain.workflow.model.TaskQuestionSchema;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import be.myrmacta.domain.workflow.model.WorkflowTypeConfig;
import be.myrmacta.domain.workflow.palette.BlockParameterUsage;
import be.myrmacta.domain.workflow.palette.port.out.BlockReferenceLookupPort;
import be.myrmacta.domain.workflow.palette.port.out.ReferenceStatus;
import be.myrmacta.domain.workflow.port.out.BpmnDraftRepository;
import be.myrmacta.domain.workflow.port.out.BpmnParserPort;
import be.myrmacta.domain.workflow.port.out.DmnDeploymentPort;
import be.myrmacta.domain.workflow.port.out.DmnDraftRepository;
import be.myrmacta.domain.workflow.port.out.TaskQuestionSchemaRepository;
import be.myrmacta.domain.workflow.port.out.WorkflowDeploymentPort;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Registre §183 — bilan de mise en service : chaque contrôle, son cas sain et son cas en écart. */
class AssessDossierTypeReadinessUseCaseImplTest {

    private static final String T = "tenant_dev";
    private static final byte[] XML = {1};
    private static final Instant NOW = Instant.parse("2026-12-23T10:00:00Z");
    private static final AccessContext.User ADMIN = AccessContext.user("admin", Set.of("TENANT_ADMIN"));

    private final DossierTypeRepository types = mock(DossierTypeRepository.class);
    private final DossierTypeAclRepository personal = mock(DossierTypeAclRepository.class);
    private final DossierTypeGroupAclRepository byGroup = mock(DossierTypeGroupAclRepository.class);
    private final UserGroupsUseCase groups = mock(UserGroupsUseCase.class);
    private final WorkflowTypeConfigRepository configs = mock(WorkflowTypeConfigRepository.class);
    private final WorkflowDeploymentPort deployments = mock(WorkflowDeploymentPort.class);
    private final BpmnDraftRepository bpmnDrafts = mock(BpmnDraftRepository.class);
    private final BpmnParserPort bpmn = mock(BpmnParserPort.class);
    private final BlockReferenceLookupPort references = mock(BlockReferenceLookupPort.class);
    private final DmnDeploymentPort decisions = mock(DmnDeploymentPort.class);
    private final DmnDraftRepository dmnDrafts = mock(DmnDraftRepository.class);
    private final TaskQuestionSchemaRepository schemas = mock(TaskQuestionSchemaRepository.class);
    private final DocumentTemplateRepository documents = mock(DocumentTemplateRepository.class);
    private final TemplateFieldReferences fieldReferences = mock(TemplateFieldReferences.class);
    private final NotificationTemplateRepository notifications = mock(NotificationTemplateRepository.class);
    private final ConnectorInstanceRepository connectors = mock(ConnectorInstanceRepository.class);
    private final ConnectorCatalog catalog = mock(ConnectorCatalog.class);
    private final TenantCalendarRepository calendar = mock(TenantCalendarRepository.class);
    private final TenantSlaSettingsRepository sla = mock(TenantSlaSettingsRepository.class);

    private final AssessDossierTypeReadinessUseCaseImpl useCase = new AssessDossierTypeReadinessUseCaseImpl(
            T, new TenantAdminGuard(), new AssessDossierTypeReadinessUseCaseImpl.Sources(
                    types, personal, byGroup, groups, configs, deployments, bpmnDrafts, bpmn, references, decisions,
                    dmnDrafts, schemas, documents, fieldReferences, notifications, connectors, catalog, calendar, sla));

    @BeforeEach
    void healthyType() {
        type(true, null, List.of());
        when(configs.findByWorkflowKey(T, "claim")).thenReturn(Optional.of(new WorkflowTypeConfig(
                UUID.randomUUID(), T, "claim", "Claim", List.of(new WorkflowStatusDefinition("OPEN", "Open", true, be.myrmacta.domain.workflow.model.StatusOutcome.values()[0])),
                List.of(be.myrmacta.domain.dossier.model.DossierStatus.OUVERT), null, List.of())));
        when(deployments.findDeployedXml(T, "claim")).thenReturn(Optional.of(XML));
        when(personal.findByType(T, "CLAIM")).thenReturn(List.of(edit("alice")));
        when(references.status(any(), any(), any())).thenReturn(ReferenceStatus.ACTIVE);
    }

    @Test
    void aHealthyTypeHasNoFindingAndIsReady() {
        ReadinessReport report = assess();
        assertThat(report.findings()).isEmpty();
        assertThat(report.ready()).isTrue();
        assertThat(report.dossierTypeCode()).isEqualTo("CLAIM");
        assertThat(report.workflowKey()).isEqualTo("claim");
    }

    @Test
    void onlyATenantAdminReadsTheReport_andAnUnknownTypeIsNotFound() {
        assertThatThrownBy(() -> useCase.assess("CLAIM", AccessContext.user("bob", Set.of("WORKFLOW_ADMIN"))))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.assess("NOPE", ADMIN)).isInstanceOf(DossierNotFoundException.class)
                .hasMessageContaining("NOPE");
    }

    @Test
    void anInactiveTypeIsABlocker() {
        type(false, null, List.of());
        assertThat(checks()).containsExactly(TYPE_INACTIVE);
        assertThat(assess().ready()).isFalse();
    }

    @Test
    void aMissingWorkflowConfigIsReported() {
        when(configs.findByWorkflowKey(T, "claim")).thenReturn(Optional.empty());
        assertThat(findings()).containsExactly(ReadinessFinding.of(WORKFLOW_CONFIG_MISSING, "claim"));
    }

    @Test
    void publicationStateDistinguishesMissingDraftAndNewerDraft() {
        when(deployments.findDeployedXml(T, "claim")).thenReturn(Optional.empty());
        assertThat(findings()).containsExactly(ReadinessFinding.of(PROCESS_MISSING, "claim"));

        when(bpmnDrafts.findByTenantIdAndProcessDefinitionKey(T, "claim")).thenReturn(Optional.of(mock(BpmnDraft.class)));
        assertThat(findings()).containsExactly(ReadinessFinding.of(PROCESS_DRAFT_PENDING, "claim"));

        when(deployments.findDeployedXml(T, "claim")).thenReturn(Optional.of(XML));
        assertThat(findings()).containsExactly(ReadinessFinding.of(PROCESS_DRAFT_NEWER, "claim"));
        assertThat(assess().ready()).isTrue();
    }

    @Test
    void missingAndInactiveReferencesNameTheStep() {
        activities(service("s1", "Courrier", Map.of()), service("s2", "", Map.of()));
        when(bpmn.extractBlockReferences(XML)).thenReturn(List.of(
                usage("s1", "documentTemplates", "letter"), usage("s2", "dossierTypes", "CHILD"),
                usage("s2", "notificationWebhooks", "w"), usage("s1", "workflowTypes", "claim"),
                usage("s1", "workflowStatuses", "OPEN"), usage("s1", "workflowStatuses", "GONE")));
        when(references.status(T, "documentTemplates", "letter")).thenReturn(ReferenceStatus.INACTIVE);
        when(references.status(T, "dossierTypes", "CHILD")).thenReturn(ReferenceStatus.MISSING);
        when(references.status(T, "workflowTypes", "claim")).thenReturn(ReferenceStatus.MISSING);

        assertThat(findings()).containsExactlyInAnyOrder(
                new ReadinessFinding(REFERENCE_INACTIVE, "s1", "Courrier", "letter", "documentTemplates"),
                new ReadinessFinding(REFERENCE_MISSING, "s2", "s2", "CHILD", "dossierTypes"),
                new ReadinessFinding(REFERENCE_MISSING, "s1", "Courrier", "GONE", "workflowStatuses"));
    }

    @Test
    void aWorkflowStatusCannotBeCheckedWithoutConfig() {
        when(configs.findByWorkflowKey(T, "claim")).thenReturn(Optional.empty());
        when(bpmn.extractBlockReferences(XML)).thenReturn(List.of(usage("s1", "workflowStatuses", "OPEN")));
        assertThat(checks()).containsExactlyInAnyOrder(WORKFLOW_CONFIG_MISSING, REFERENCE_MISSING);
    }

    @Test
    void aConnectorIsShownByItsNameAndItsConfigurationIsValidated() {
        UUID id = UUID.randomUUID();
        var instance = new ConnectorInstanceData(id, T, "Registre", "http", true, Map.of("url", "x"));
        when(connectors.findByIdAndTenantId(id, T)).thenReturn(Optional.of(instance));
        var definition = mock(ConnectorDefinition.class);
        when(catalog.get("http")).thenReturn(definition);
        activities(service("c", "Appel", Map.of("connectorInstanceId", id.toString())),
                service("d", "Autre", Map.of("connectorInstanceId", "pas-un-uuid")));
        when(bpmn.extractBlockReferences(XML)).thenReturn(List.of(usage("c", "connectorInstances", id.toString())));
        when(references.status(T, "connectorInstances", id.toString())).thenReturn(ReferenceStatus.INACTIVE);

        assertThat(findings()).containsExactly(
                new ReadinessFinding(REFERENCE_INACTIVE, "c", "Appel", "Registre", "connectorInstances"));

        org.mockito.Mockito.doThrow(new IllegalArgumentException("secret=hunter2")).when(definition).validate(any());
        assertThat(findings()).contains(
                new ReadinessFinding(CONNECTOR_INCOMPLETE, "c", "Appel", "Registre", "connectorInstances"));
        assertThat(findings().toString()).doesNotContain("hunter2");
    }

    @Test
    void decisionsMustBePublished() {
        when(bpmn.extractReferencedDecisionKeys(XML)).thenReturn(Set.of("ok", "drafted", "absent"));
        when(decisions.findDeploymentInfo(T, "ok")).thenReturn(Optional.of(mock(DecisionTableDeploymentInfo.class)));
        when(dmnDrafts.findByTenantIdAndDecisionKey(T, "drafted")).thenReturn(Optional.of(mock(DmnDraft.class)));

        assertThat(findings()).containsExactly(
                new ReadinessFinding(DECISION_MISSING, null, null, "absent", "dmnTables"),
                new ReadinessFinding(DECISION_DRAFT_PENDING, null, null, "drafted", "dmnTables"));
    }

    @Test
    void aTaskWithoutAnyoneIsAWarning_externalAndAssignedTasksAreNot() {
        activities(task("t1", null, List.of(), List.of(), null, Map.of()),
                task("t2", "bob", List.of(), List.of(), null, Map.of()),
                task("t3", " ", List.of("u"), List.of(), null, Map.of()),
                task("t4", null, List.of(), List.of(), "user-question:q", Map.of("portalRecipient", "variable:mail")));
        when(schemas.findByKey(T, "q")).thenReturn(Optional.of(mock(TaskQuestionSchema.class)));

        assertThat(findings()).containsExactly(new ReadinessFinding(STEP_WITHOUT_ASSIGNEE, "t1", "t1", null, null));
        assertThat(assess().ready()).isTrue();
    }

    @Test
    void anUnknownQuestionSchemaIsABlocker() {
        activities(task("t1", "bob", List.of(), List.of(), "user-question:absent", Map.of()),
                task("t2", "bob", List.of(), List.of(), "other", Map.of()));
        assertThat(findings()).containsExactly(
                new ReadinessFinding(QUESTION_SCHEMA_MISSING, "t1", "t1", "absent", "questionSchemas"));
    }

    @Test
    void someoneMustBeAbleToEdit() {
        when(personal.findByType(T, "CLAIM")).thenReturn(List.of(entry("alice", DossierPermission.VIEW)));
        assertThat(findings()).containsExactly(ReadinessFinding.of(NO_ACCESS, "CLAIM"));

        when(byGroup.findByType(T, "CLAIM")).thenReturn(List.of(group("VIEWERS", DossierPermission.VIEW)));
        assertThat(checks()).containsExactly(NO_ACCESS);

        when(byGroup.findByType(T, "CLAIM")).thenReturn(List.of(group("HR", DossierPermission.EDIT)));
        knownGroup("HR", null, "carol");
        assertThat(checks()).isEmpty();
    }

    @Test
    void anAccessGroupWithoutMembersIsReported() {
        when(byGroup.findByType(T, "CLAIM")).thenReturn(List.of(group("HR", DossierPermission.EDIT)));
        knownGroup("HR", null);
        assertThat(findings()).containsExactly(new ReadinessFinding(GROUP_EMPTY, null, null, "HR", "userGroups"));

        knownGroup("HR", "idp-hr");
        assertThat(checks()).containsExactly(GROUP_NO_KNOWN_MEMBER);
    }

    @Test
    void theGroupOfAStepMustExistAndBeAbleToEdit() {
        activities(task("t1", null, List.of(), List.of("HR"), null, Map.of()));
        assertThat(findings()).containsExactly(new ReadinessFinding(GROUP_MISSING, "t1", "t1", "HR", "userGroups"));

        knownGroup("HR", null, "bob", "carol");
        assertThat(checks()).containsExactly(GROUP_WITHOUT_ACCESS);

        when(personal.findByType(T, "CLAIM")).thenReturn(List.of(edit("bob")));
        assertThat(checks()).containsExactly(GROUP_PARTIAL_ACCESS);

        when(personal.findByType(T, "CLAIM")).thenReturn(List.of(edit("bob"), edit("carol")));
        assertThat(checks()).isEmpty();

        when(personal.findByType(T, "CLAIM")).thenReturn(List.of(edit("alice")));
        when(byGroup.findByType(T, "CLAIM")).thenReturn(List.of(group("HR", DossierPermission.EDIT)));
        assertThat(checks()).isEmpty();
    }

    @Test
    void theSortingGroupOfAMailRouteOnlyHasToExistAndHaveMembers() {
        activities(service("r", "Router", Map.of("groupeTri", "COURRIER")));
        assertThat(findings()).containsExactly(
                new ReadinessFinding(GROUP_MISSING, "r", "Router", "COURRIER", "userGroups"));

        knownGroup("COURRIER", null, "bob");
        assertThat(checks()).isEmpty();
    }

    @Test
    void theLanguageWrittenInAStepIsCheckedAgainstTheActiveTemplates() {
        activities(service("n", "Avis", Map.of("notificationTemplate", "avis", "notificationLocale", "nl",
                "notificationVariant", "std")),
                service("d", "Lettre", Map.of("documentType", "lettre", "documentLocale", "fr")));
        assertThat(findings()).containsExactly(
                new ReadinessFinding(TEMPLATE_UNRESOLVABLE, "n", "Avis", "avis", "notificationTemplates"),
                new ReadinessFinding(TEMPLATE_UNRESOLVABLE, "d", "Lettre", "lettre", "documentTemplates"));

        when(notifications.findBestActive(T, "avis", "std", "nl")).thenReturn(Optional.of(notificationIn("fr")));
        when(documents.findBestActive(T, "lettre", null, "fr")).thenReturn(Optional.of(documentIn("FR")));
        assertThat(findings()).containsExactly(
                new ReadinessFinding(LANGUAGE_MISSING, "n", "Avis", "avis (nl)", "notificationTemplates"));

        when(documents.findBestActive(T, "lettre", null, "fr")).thenReturn(Optional.of(documentIn(null)));
        assertThat(findings()).contains(
                new ReadinessFinding(LANGUAGE_MISSING, "d", "Lettre", "lettre (fr)", "documentTemplates"));
    }

    @Test
    void aTemplateThatCitesAFieldTheTypeDoesNotDeclareIsAWarningThatDoesNotBlock() {
        typeWithFields(false, List.of(field("motif")));
        String html = "<p th:text=\"${dossierFields.motfi}\"/>";
        activities(service("d", "Lettre", Map.of("documentType", "lettre")));
        when(documents.findBestActive(T, "lettre", null, null)).thenReturn(Optional.of(documentCiting(html)));
        when(fieldReferences.dossierFieldsIn(html)).thenReturn(Set.of("motfi"));

        assertThat(findings()).containsExactly(new ReadinessFinding(
                TEMPLATE_UNKNOWN_FIELD, "d", "Lettre", "lettre (dossierFields.motfi)", "documentTemplates"));
        assertThat(assess().ready()).isTrue();

        when(fieldReferences.dossierFieldsIn(html)).thenReturn(Set.of("motif"));
        assertThat(findings()).isEmpty();
    }

    @Test
    void aTypeThatAllowsUnknownFieldsNeverWarnsAboutThem() {
        typeWithFields(true, List.of(field("motif")));
        activities(service("d", "Lettre", Map.of("documentType", "lettre")));
        when(documents.findBestActive(T, "lettre", null, null))
                .thenReturn(Optional.of(documentCiting("<p th:text=\"${dossierFields.motfi}\"/>")));
        when(fieldReferences.dossierFieldsIn(any())).thenReturn(Set.of("motfi"));

        assertThat(findings()).isEmpty();
    }

    @Test
    void aStepWhoseVariantOrLocaleComesFromAVariableIsNotCheckedForUnknownFields() {
        typeWithFields(false, List.of(field("motif")));
        activities(service("d", "Lettre", Map.of("documentType", "lettre", "documentVariant", "variable:v")));
        when(documents.findBestActive(T, "lettre", null, null))
                .thenReturn(Optional.of(documentCiting("<p th:text=\"${dossierFields.motfi}\"/>")));
        when(fieldReferences.dossierFieldsIn(any())).thenReturn(Set.of("motfi"));

        assertThat(findings()).isEmpty();
    }

    @Test
    void aTemplateAllowedOnTheTypeAndOfferedInADocumentGenerationFormIsChecked() {
        typeWithFields(false, List.of(field("motif")), List.of("lettre"));
        activities(task("g", "bob", List.of(), List.of(), "document-generation", Map.of()));
        when(documents.findActiveByTemplateKeysIn(T, List.of("lettre")))
                .thenReturn(List.of(documentCiting("<p th:text=\"${dossierFields.motfi}\"/>")));
        when(fieldReferences.dossierFieldsIn(any())).thenReturn(Set.of("motfi"));

        assertThat(findings()).containsExactly(new ReadinessFinding(
                TEMPLATE_UNKNOWN_FIELD, "g", "g", "lettre (dossierFields.motfi)", "documentTemplates"));
        assertThat(assess().ready()).isTrue();
    }

    @Test
    void withoutADocumentGenerationFormTheAllowedTemplatesAreNotChecked() {
        typeWithFields(false, List.of(field("motif")), List.of("lettre"));
        activities(task("g", "bob", List.of(), List.of(), null, Map.of()));
        when(documents.findActiveByTemplateKeysIn(T, List.of("lettre")))
                .thenReturn(List.of(documentCiting("<p th:text=\"${dossierFields.motfi}\"/>")));

        assertThat(findings()).isEmpty();
        verify(documents, never()).findActiveByTemplateKeysIn(any(), any());
    }

    @Test
    void aTypeThatAllowsUnknownFieldsIsNotCheckedForItsAllowedTemplates() {
        typeWithFields(true, List.of(field("motif")), List.of("lettre"));
        activities(task("g", "bob", List.of(), List.of(), "document-generation", Map.of()));
        when(documents.findActiveByTemplateKeysIn(T, List.of("lettre")))
                .thenReturn(List.of(documentCiting("<p th:text=\"${dossierFields.motfi}\"/>")));

        assertThat(findings()).isEmpty();
        verify(documents, never()).findActiveByTemplateKeysIn(any(), any());
    }

    @Test
    void everyActiveVersionOfAnAllowedTemplateIsCheckedWithoutDuplicatePerField() {
        typeWithFields(false, List.of(field("motif")), List.of("lettre"));
        activities(task("g", "bob", List.of(), List.of(), "document-generation", Map.of()));
        String citingMotfi = "<p th:text=\"${dossierFields.motfi}\"/>";
        String citingSujets = "<p th:text=\"${dossierFields.sujets}\"/>";
        when(documents.findActiveByTemplateKeysIn(T, List.of("lettre"))).thenReturn(List.of(
                activeVersion(null, "fr", citingMotfi),
                activeVersion("std", "nl", citingSujets),
                activeVersion(null, "en", citingMotfi)));
        when(fieldReferences.dossierFieldsIn(citingMotfi)).thenReturn(Set.of("motfi"));
        when(fieldReferences.dossierFieldsIn(citingSujets)).thenReturn(Set.of("sujets"));

        assertThat(findings()).containsExactly(
                new ReadinessFinding(TEMPLATE_UNKNOWN_FIELD, "g", "g", "lettre (dossierFields.motfi)", "documentTemplates"),
                new ReadinessFinding(TEMPLATE_UNKNOWN_FIELD, "g", "g", "lettre (dossierFields.sujets)", "documentTemplates"));
    }

    @Test
    void valuesTakenFromVariablesAreNotGuessed_andInactiveTemplatesAreReportedOnce() {
        activities(service("n", "Avis", Map.of("notificationTemplate", "avis", "notificationLocale", "variable:lang")),
                service("m", "Autre", Map.of("notificationTemplate", "avis", "notificationVariant", "variable:v")),
                service("d", "Lettre", Map.of("documentType", "lettre")));
        when(documents.findBestActive(T, "lettre", null, null)).thenReturn(Optional.of(documentIn("fr")));
        assertThat(checks()).isEmpty();

        when(references.status(T, "documentTemplates", "lettre")).thenReturn(ReferenceStatus.MISSING);
        when(documents.findBestActive(T, "lettre", null, null)).thenReturn(Optional.empty());
        assertThat(checks()).isEmpty();
    }

    @Test
    void aNotificationTemplateThatIsNotActiveIsReported() {
        activities(service("n", "Avis", Map.of("notificationTemplate", "avis", "notificationLocale", "nl")));
        when(references.status(T, "notificationTemplates", "avis")).thenReturn(ReferenceStatus.MISSING);
        assertThat(findings()).containsExactly(
                new ReadinessFinding(REFERENCE_MISSING, "n", "Avis", "avis", "notificationTemplates"));

        when(references.status(T, "notificationTemplates", "avis")).thenReturn(ReferenceStatus.INACTIVE);
        assertThat(findings()).containsExactly(
                new ReadinessFinding(REFERENCE_INACTIVE, "n", "Avis", "avis", "notificationTemplates"));
    }

    @Test
    void documentTemplatesAllowedOnTheTypeMustBeActive() {
        type(true, null, List.of("a", "b"));
        when(references.status(T, "documentTemplates", "b")).thenReturn(ReferenceStatus.INACTIVE);
        assertThat(findings()).containsExactly(
                new ReadinessFinding(ALLOWED_TEMPLATE_NOT_ACTIVE, null, null, "b", "documentTemplates"));
    }

    @Test
    void workingDayDeadlinesNeedHolidaysInTheCalendar() {
        activities(service("c", "Échéance", Map.of("delaiOuvrable", "OUVRABLE")));
        assertThat(checks()).containsExactly(CALENDAR_WITHOUT_HOLIDAYS);
        activities(service("c", "Échéance", Map.of("rappelOuvrable", "OUVRABLE")));
        assertThat(checks()).containsExactly(CALENDAR_WITHOUT_HOLIDAYS);
        activities(service("c", "Échéance", Map.of("delaiOuvrable", "CALENDAIRE")));
        assertThat(checks()).isEmpty();

        activities(service("c", "Échéance", Map.of("delaiOuvrable", "OUVRABLE")));
        var holidays = new be.myrmacta.domain.deadline.model.TenantCalendar("UTC",
                be.myrmacta.domain.deadline.model.WeekendPattern.SATURDAY_SUNDAY,
                List.of(CalendarEntry.day(LocalDate.of(2027, 1, 1), CalendarEntry.Nature.CLOSED, "Nouvel an")), List.of());
        when(calendar.find(T)).thenReturn(Optional.of(
                new TenantCalendarRepository.StoredTenantCalendar(T, holidays, NOW, "admin")));
        assertThat(checks()).isEmpty();
    }

    @Test
    void anSlaTargetWithoutAlertingIsAWarning() {
        type(true, 48, List.of());
        assertThat(checks()).containsExactly(SLA_ALERTS_OFF);

        when(sla.findByTenantId(T)).thenReturn(Optional.of(new TenantSlaSettings(T, 95, NOW, "admin")));
        assertThat(checks()).containsExactly(SLA_ALERTS_OFF);
    }

    @Test
    void blockersComeFirst() {
        type(false, 48, List.of());
        when(personal.findByType(T, "CLAIM")).thenReturn(List.of());
        assertThat(checks()).containsExactly(TYPE_INACTIVE, NO_ACCESS, SLA_ALERTS_OFF);
    }

    private void type(boolean active, Integer slaHours, List<String> templateKeys) {
        when(types.findByCode(T, "CLAIM")).thenReturn(Optional.of(new DossierType(UUID.randomUUID(), T, "CLAIM", "Claim",
                "claim", active, false, List.of(), null, false, slaHours, templateKeys, "a", "a")));
    }

    private void typeWithFields(boolean allowUnknownFields, List<be.myrmacta.domain.dossier.model.FieldDefinition> fields) {
        typeWithFields(allowUnknownFields, fields, List.of());
    }

    private void typeWithFields(boolean allowUnknownFields, List<be.myrmacta.domain.dossier.model.FieldDefinition> fields,
            List<String> templateKeys) {
        when(types.findByCode(T, "CLAIM")).thenReturn(Optional.of(new DossierType(UUID.randomUUID(), T, "CLAIM", "Claim",
                "claim", true, allowUnknownFields, fields, null, false, null, templateKeys, "a", "a")));
    }

    private static be.myrmacta.domain.dossier.model.FieldDefinition field(String name) {
        return new be.myrmacta.domain.dossier.model.FieldDefinition(
                name, name, be.myrmacta.domain.dossier.model.FieldType.STRING, false, null, List.of(), null, false);
    }

    private ReadinessReport assess() {
        return useCase.assess("CLAIM", ADMIN);
    }

    private List<ReadinessFinding> findings() {
        return assess().findings();
    }

    private List<ReadinessCheck> checks() {
        return findings().stream().map(ReadinessFinding::check).toList();
    }

    private void activities(ProcessActivity... activities) {
        when(bpmn.extractActivities(XML)).thenReturn(List.of(activities));
    }

    private void knownGroup(String code, String idpGroup, String... members) {
        when(groups.list()).thenReturn(List.of(new UserGroup(T, code, code, idpGroup, Set.of(members))));
        when(groups.membersOf(code)).thenReturn(Set.of(members));
    }

    private static ProcessActivity service(String id, String name, Map<String, String> attributes) {
        return new ProcessActivity(id, name, false, null, null, null, null, attributes);
    }

    private static ProcessActivity task(String id, String assignee, List<String> users, List<String> groups,
            String formKey, Map<String, String> attributes) {
        return new ProcessActivity(id, null, true, assignee, users, groups, formKey, attributes);
    }

    private static BlockParameterUsage usage(String activity, String source, String value) {
        return new BlockParameterUsage(activity, "block", "param", source, value);
    }

    private static DossierTypeAclEntry entry(String user, DossierPermission permission) {
        return new DossierTypeAclEntry(T, "CLAIM", user, permission);
    }

    private static DossierTypeAclEntry edit(String user) {
        return entry(user, DossierPermission.EDIT);
    }

    private static DossierTypeGroupAclEntry group(String code, DossierPermission permission) {
        return new DossierTypeGroupAclEntry(T, "CLAIM", code, permission);
    }

    private static NotificationTemplate notificationIn(String locale) {
        return new NotificationTemplate(UUID.randomUUID(), "avis", null, locale, "Avis", 1, TemplateStatus.ACTIVE,
                "s", "b", null, T, NOW, NOW, "a");
    }

    private static DocumentTemplate documentIn(String locale) {
        return new DocumentTemplate(UUID.randomUUID(), "lettre", null, locale, "Lettre", 1, TemplateStatus.ACTIVE,
                "<p/>", T, NOW, NOW, "a");
    }

    private static DocumentTemplate documentCiting(String htmlContent) {
        return new DocumentTemplate(UUID.randomUUID(), "lettre", null, null, "Lettre", 1, TemplateStatus.ACTIVE,
                htmlContent, T, NOW, NOW, "a");
    }

    private static DocumentTemplate activeVersion(String variant, String locale, String htmlContent) {
        return new DocumentTemplate(UUID.randomUUID(), "lettre", variant, locale, "Lettre", 1, TemplateStatus.ACTIVE,
                htmlContent, T, NOW, NOW, "a");
    }
}

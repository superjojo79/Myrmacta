package be.myrmacta.domain.parcours.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.model.FieldType;
import be.myrmacta.domain.parcours.model.Parcours;
import be.myrmacta.domain.parcours.model.ParcoursDefinition;
import be.myrmacta.domain.parcours.model.ParcoursNotFoundException;
import be.myrmacta.domain.parcours.port.in.CompileParcoursUseCase;
import be.myrmacta.domain.parcours.port.out.ParcoursRepository;
import be.myrmacta.domain.workflow.model.DraftArtifactType;
import be.myrmacta.domain.workflow.model.InvalidBpmnException;
import be.myrmacta.domain.workflow.model.ProposedWorkflowConfig;
import be.myrmacta.domain.workflow.model.Provenance;
import be.myrmacta.domain.workflow.model.StatusOutcome;
import be.myrmacta.domain.workflow.model.TaskQuestionSchema;
import be.myrmacta.domain.workflow.model.UnknownBlockReferenceException;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import be.myrmacta.domain.workflow.palette.InactiveBlockReference;
import be.myrmacta.domain.workflow.port.in.ProposeDraftUseCase;
import be.myrmacta.domain.workflow.port.out.TaskQuestionSchemaRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.model.FieldType;
import be.myrmacta.domain.workflow.model.TaskQuestionSchema;
import java.util.List;
import be.myrmacta.domain.workflow.model.WorkflowTypeConfig;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** TODO §88 (LC5) — compilation d'un parcours enregistré en brouillon BPMN : à blanc, dépôt, aperçu, avertissements. */
class CompileParcoursUseCaseImplTest {

    /** Analyse vide : ces tests ne portent pas sur le contenu des requêtes (#315). */
    private static final be.myrmacta.domain.parcours.port.out.ConnectorRequestParser PARSER =
            expression -> new be.myrmacta.domain.parcours.model.RequestNode.Obj(java.util.List.of());

    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");
    private static final AccessContext.User ADMIN = AccessContext.user("alice", Set.of("WORKFLOW_ADMIN"));
    private static final AccessContext.User NOBODY = AccessContext.user("bob", Set.of("USER"));

    private static final ParcoursDefinition DEFINITION = new ParcoursDefinition(
            List.of(
                    new WorkflowStatusDefinition("OUVERT", "Ouvert", true, StatusOutcome.NONE),
                    new WorkflowStatusDefinition("VALIDE", "Validé", false, StatusOutcome.COMPLETED)),
            List.of(DossierStatus.OUVERT, DossierStatus.EN_COURS),
            DossierStatus.EN_COURS,
            List.of(new ParcoursDefinition.Step("fin", "Fin", ParcoursDefinition.Kind.SET_WORKFLOW_STATUS,
                    Map.of("targetWorkflowStatus", "VALIDE"), null, null, null)));

    private ParcoursRepository repository;
    private ProposeDraftUseCase propose;
    private TaskQuestionSchemaRepository schemas;
    private WorkflowTypeConfigRepository configs;
    private CompileParcoursUseCaseImpl useCase;

    @BeforeEach
    void setUp() {
        repository = mock(ParcoursRepository.class);
        propose = mock(ProposeDraftUseCase.class);
        schemas = mock(TaskQuestionSchemaRepository.class);
        configs = mock(WorkflowTypeConfigRepository.class);
        when(configs.findByWorkflowKey(anyString(), anyString())).thenReturn(Optional.empty());
        when(schemas.findByKey(anyString(), anyString())).thenReturn(Optional.empty());
        when(propose.validateBpmn(any(), anyString(), anyString(), any())).thenReturn(List.of());
        useCase = new CompileParcoursUseCaseImpl("t1", Clock.fixed(NOW, ZoneOffset.UTC), new TenantAdminGuard(), repository,
                propose, schemas, configs, PARSER);
    }

    private static Parcours stored() {
        return new Parcours(UUID.randomUUID(), "t1", "sinistre", "Sinistre", DEFINITION, 1, "c", "c", NOW, NOW, null, null);
    }

    private static ProposeDraftUseCase.Proposal proposal(List<InactiveBlockReference> inactive) {
        return new ProposeDraftUseCase.Proposal(DraftArtifactType.BPMN, "sinistre", NOW, false, inactive);
    }

    @Test
    void refusesAnActorWithoutADesignRole() {
        assertThatThrownBy(() -> useCase.compile(NOBODY, Provenance.PARCOURS, "sinistre", true, false))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.preview(NOBODY, "sinistre", "S", DEFINITION)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(repository, propose);
    }

    @Test
    void failsOnAnUnknownParcours() {
        when(repository.findByKey("t1", "absent")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> useCase.compile(ADMIN, Provenance.PARCOURS, "absent", true, false))
                .isInstanceOf(ParcoursNotFoundException.class);
    }

    @Test
    void dryRunValidatesWithTheDeploymentChecksAndWritesNothing() {
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.of(stored()));
        CompileParcoursUseCase.Result result = useCase.compile(ADMIN, Provenance.PARCOURS, "sinistre", true, false);
        assertThat(result.proposal()).isNull();
        assertThat(result.compiled().xml()).contains("sinistre");
        assertThat(result.compiled().sha256()).hasSize(64);
        ArgumentCaptor<ProposedWorkflowConfig> config = ArgumentCaptor.forClass(ProposedWorkflowConfig.class);
        verify(propose).validateBpmn(eq(ADMIN), eq("sinistre"), eq(result.compiled().xml()), config.capture());
        assertThat(config.getValue().allowedDossierStatuses()).containsExactly(DossierStatus.OUVERT, DossierStatus.EN_COURS);
        assertThat(config.getValue().onStartDossierStatus()).isEqualTo(DossierStatus.EN_COURS);
        assertThat(config.getValue().statusDefinitions()).hasSize(2);
        assertThat(config.getValue().label()).isEqualTo("Sinistre");
        assertThat(config.getValue().observerUserIds()).isEmpty();
        verify(propose, never()).proposeBpmn(any(), any(), anyString(), anyString(), any(), anyBoolean());
        verify(repository, never()).markCompiled(anyString(), anyString(), any(), anyString());
    }

    @Test
    void proposesTheDraftAndRemembersTheCompilation() {
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.of(stored()));
        ProposeDraftUseCase.Proposal proposal = proposal(List.of());
        when(propose.proposeBpmn(any(), any(), anyString(), anyString(), any(), anyBoolean())).thenReturn(proposal);
        CompileParcoursUseCase.Result result = useCase.compile(ADMIN, Provenance.PARCOURS, "sinistre", false, true);
        assertThat(result.proposal()).isSameAs(proposal);
        verify(propose).proposeBpmn(eq(ADMIN), eq(Provenance.PARCOURS), eq("sinistre"), eq(result.compiled().xml()), any(), eq(true));
        verify(propose, never()).validateBpmn(any(), anyString(), anyString(), any());
        verify(repository).markCompiled("t1", "sinistre", NOW, result.compiled().sha256());
        assertThat(result.compiled().warnings()).isEmpty();
    }

    @Test
    void aRecompilationKeepsTheObserversOfTheWorkflow() {
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.of(stored()));
        when(configs.findByWorkflowKey("t1", "sinistre")).thenReturn(Optional.of(new WorkflowTypeConfig(UUID.randomUUID(), "t1",
                "sinistre", "Sinistre", DEFINITION.statuses(), DEFINITION.allowedDossierStatuses(), null, List.of("carol"), "c", "c")));
        when(propose.proposeBpmn(any(), any(), anyString(), anyString(), any(), anyBoolean())).thenReturn(proposal(List.of()));
        useCase.compile(ADMIN, Provenance.PARCOURS, "sinistre", false, false);
        ArgumentCaptor<ProposedWorkflowConfig> config = ArgumentCaptor.forClass(ProposedWorkflowConfig.class);
        verify(propose).proposeBpmn(any(), any(), anyString(), anyString(), config.capture(), anyBoolean());
        assertThat(config.getValue().observerUserIds()).containsExactly("carol");
    }

    @Test
    void warningsReadTheNamesAndTypesOfTheReferencedSchema() {
        ParcoursDefinition branching = new ParcoursDefinition(DEFINITION.statuses(), DEFINITION.allowedDossierStatuses(), null,
                List.of(
                        new ParcoursDefinition.Step("saisie", "Saisie", ParcoursDefinition.Kind.QUESTION,
                                Map.of("schemaKey", "avis"), null, null, null),
                        new ParcoursDefinition.Step("choix", "Choix", ParcoursDefinition.Kind.DECISION, Map.of(), null,
                                List.of(new ParcoursDefinition.Branch("montant", ParcoursDefinition.Operator.GT, "100", "fin")), "fin"),
                        DEFINITION.steps().getFirst()));
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.of(
                new Parcours(UUID.randomUUID(), "t1", "sinistre", "Sinistre", branching, 1, "c", "c", NOW, NOW, null, null)));
        when(schemas.findByKey("t1", "avis")).thenReturn(Optional.of(new TaskQuestionSchema(UUID.randomUUID(), "t1", "avis", "Avis",
                List.of(new FieldDefinition("montant", "Montant", FieldType.STRING, false, null, null, null, false, null, null, null, null,
                        null, null, false, null, null)), "c", "c")));
        CompileParcoursUseCase.Result result = useCase.compile(ADMIN, Provenance.PARCOURS, "sinistre", true, false);
        assertThat(result.compiled().warnings()).singleElement().asString().contains("montant").contains("is text");
    }

    @Test
    void turnsInactiveReferencesIntoWarningsWithoutChangingTheDigest() {
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.of(stored()));
        InactiveBlockReference ref = new InactiveBlockReference("etape1", "documentType", "template", "courrier");
        when(propose.validateBpmn(any(), anyString(), anyString(), any())).thenReturn(List.of(ref));
        CompileParcoursUseCase.Result dry = useCase.compile(ADMIN, Provenance.PARCOURS, "sinistre", true, false);
        assertThat(dry.compiled().warnings()).hasSize(1);
        assertThat(dry.compiled().warnings().get(0))
                .startsWith("step etape1: documentType 'courrier' exists but is not active yet")
                .contains("publishing the draft will be refused until it is activated");

        when(propose.proposeBpmn(any(), any(), anyString(), anyString(), any(), anyBoolean())).thenReturn(proposal(List.of(ref)));
        CompileParcoursUseCase.Result written = useCase.compile(ADMIN, Provenance.PARCOURS, "sinistre", false, false);
        assertThat(written.compiled().warnings()).hasSize(1);
        assertThat(written.compiled().sha256()).isEqualTo(dry.compiled().sha256());
        assertThat(written.compiled().xml()).isEqualTo(dry.compiled().xml());
        assertThat(written.compiled().elements()).isEqualTo(dry.compiled().elements()).isPositive();
    }

    @Test
    void previewReturnsTheCompiledBpmnAndNoProblemWhenAccepted() {
        CompileParcoursUseCase.Preview preview = useCase.preview(ADMIN, "sinistre", "Sinistre", DEFINITION);
        assertThat(preview.problem()).isNull();
        assertThat(preview.compiled().xml()).contains("sinistre");
        verify(propose).validateBpmn(eq(ADMIN), eq("sinistre"), eq(preview.compiled().xml()), any());
        verifyNoInteractions(repository);
    }

    @Test
    void previewRendersARefusalAsAProblemInsteadOfThrowing() {
        when(propose.validateBpmn(any(), anyString(), anyString(), any())).thenThrow(new InvalidBpmnException("pas déployable"));
        CompileParcoursUseCase.Preview preview = useCase.preview(ADMIN, "sinistre", "Sinistre", DEFINITION);
        assertThat(preview.problem()).isEqualTo("pas déployable");
        assertThat(preview.compiled().xml()).isNotBlank();

        org.mockito.Mockito.doThrow(new UnknownBlockReferenceException("a", "p", "v"))
                .when(propose).validateBpmn(any(), anyString(), anyString(), any());
        assertThat(useCase.preview(ADMIN, "sinistre", "Sinistre", DEFINITION).problem()).isNotBlank();
    }

    @Test
    void previewKeepsTheInactiveReferenceWarnings() {
        when(propose.validateBpmn(any(), anyString(), anyString(), any()))
                .thenReturn(List.of(new InactiveBlockReference("a", "p", "s", "v")));
        assertThat(useCase.preview(ADMIN, "sinistre", "Sinistre", DEFINITION).compiled().warnings()).hasSize(1);
    }

    @Test
    void readsTheFieldsOfTheReferencedQuestionSchemas() {
        ParcoursDefinition withQuestion = new ParcoursDefinition(DEFINITION.statuses(), DEFINITION.allowedDossierStatuses(), null,
                List.of(new ParcoursDefinition.Step("saisie", "Saisie", ParcoursDefinition.Kind.QUESTION,
                        Map.of("schemaKey", "avis"), "fin", null, null),
                        DEFINITION.steps().get(0)));
        when(schemas.findByKey("t1", "avis")).thenReturn(Optional.of(new TaskQuestionSchema(UUID.randomUUID(), "t1", "avis", "Avis",
                List.of(new FieldDefinition("montant", "Montant", FieldType.NUMBER, false, null, null, null, null, null, null, null, null, null, null, null, null, null, null)), "c", "c")));
        CompileParcoursUseCase.Preview known = useCase.preview(ADMIN, "sinistre", "Sinistre", withQuestion);
        verify(schemas, org.mockito.Mockito.atLeastOnce()).findByKey("t1", "avis");
        assertThat(known.compiled().xml()).contains("avis");
    }
}

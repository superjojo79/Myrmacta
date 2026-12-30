package be.myrmacta.domain.parcours.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.parcours.model.InvalidParcoursException;
import be.myrmacta.domain.parcours.model.Parcours;
import be.myrmacta.domain.parcours.model.ParcoursConflictException;
import be.myrmacta.domain.parcours.model.ParcoursDefinition;
import be.myrmacta.domain.parcours.model.ParcoursNotFoundException;
import be.myrmacta.domain.parcours.port.in.ManageParcoursUseCase.SaveCommand;
import be.myrmacta.domain.parcours.port.out.ParcoursRepository;
import be.myrmacta.domain.workflow.model.StatusOutcome;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** TODO §88 (LC5) — gestion des parcours : rôle, version attendue, définition toujours compilable. */
class ManageParcoursUseCaseImplTest {

    /** Analyse vide : ces tests ne portent pas sur le contenu des requêtes (#315). */
    private static final be.myrmacta.domain.parcours.port.out.ConnectorRequestParser PARSER =
            expression -> new be.myrmacta.domain.parcours.model.RequestNode.Obj(java.util.List.of());

    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");
    private static final Instant BEFORE = Instant.parse("2026-01-01T00:00:00Z");
    private static final AccessContext.User ADMIN = AccessContext.user("alice", Set.of("TENANT_ADMIN"));
    private static final AccessContext.User NOBODY = AccessContext.user("bob", Set.of("USER"));

    private static final ParcoursDefinition DEFINITION = new ParcoursDefinition(
            List.of(
                    new WorkflowStatusDefinition("OUVERT", "Ouvert", true, StatusOutcome.NONE),
                    new WorkflowStatusDefinition("VALIDE", "Validé", false, StatusOutcome.COMPLETED)),
            List.of(DossierStatus.OUVERT),
            null,
            List.of(new ParcoursDefinition.Step("fin", "Fin", ParcoursDefinition.Kind.SET_WORKFLOW_STATUS,
                    Map.of("targetWorkflowStatus", "VALIDE"), null, null, null)));

    private ParcoursRepository repository;
    private ManageParcoursUseCaseImpl useCase;

    @BeforeEach
    void setUp() {
        repository = mock(ParcoursRepository.class);
        when(repository.save(any(), any())).thenReturn(true);
        useCase = new ManageParcoursUseCaseImpl("t1", Clock.fixed(NOW, ZoneOffset.UTC), new TenantAdminGuard(), repository, PARSER);
    }

    private static Parcours stored(int version) {
        return new Parcours(UUID.randomUUID(), "t1", "sinistre", "Ancien", DEFINITION, version, "carol", "dave", BEFORE, BEFORE,
                BEFORE, "sha");
    }

    @Test
    void refusesEveryOperationToAnActorWithoutADesignRole() {
        assertThatThrownBy(() -> useCase.list(NOBODY)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.get(NOBODY, "k")).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.save(NOBODY, new SaveCommand("sinistre", "L", DEFINITION, null)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.delete(NOBODY, "k", null)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void listsAndGetsWithinTheTenant() {
        when(repository.list("t1")).thenReturn(List.of(stored(1)));
        assertThat(useCase.list(ADMIN)).hasSize(1);
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.of(stored(2)));
        assertThat(useCase.get(ADMIN, "sinistre").version()).isEqualTo(2);
        assertThatThrownBy(() -> useCase.get(ADMIN, "absent"))
                .isInstanceOf(ParcoursNotFoundException.class)
                .hasMessageContaining("absent");
    }

    @Test
    void createsAtVersionOneWithTheActorAndTheClock() {
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.empty());
        Parcours created = useCase.save(ADMIN, new SaveCommand("sinistre", "Sinistre", DEFINITION, null));
        assertThat(created.version()).isEqualTo(1);
        assertThat(created.tenantId()).isEqualTo("t1");
        assertThat(created.key()).isEqualTo("sinistre");
        assertThat(created.label()).isEqualTo("Sinistre");
        assertThat(created.createdBy()).isEqualTo("alice");
        assertThat(created.updatedBy()).isEqualTo("alice");
        assertThat(created.createdAt()).isEqualTo(NOW);
        assertThat(created.updatedAt()).isEqualTo(NOW);
        assertThat(created.lastCompiledAt()).isNull();
        assertThat(created.lastCompiledSha256()).isNull();
        verify(repository).save(created, null);
    }

    @Test
    void refusesToCreateWithAnExpectedVersion() {
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> useCase.save(ADMIN, new SaveCommand("sinistre", "S", DEFINITION, 1)))
                .isInstanceOf(ParcoursNotFoundException.class);
        verify(repository, never()).save(any(), any());
    }

    @Test
    void updatesKeepingTheCreationDataAndBumpingTheVersion() {
        Parcours current = stored(3);
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.of(current));
        Parcours updated = useCase.save(ADMIN, new SaveCommand("sinistre", "Nouveau", DEFINITION, 3));
        assertThat(updated.id()).isEqualTo(current.id());
        assertThat(updated.version()).isEqualTo(4);
        assertThat(updated.label()).isEqualTo("Nouveau");
        assertThat(updated.createdBy()).isEqualTo("carol");
        assertThat(updated.updatedBy()).isEqualTo("alice");
        assertThat(updated.createdAt()).isEqualTo(BEFORE);
        assertThat(updated.updatedAt()).isEqualTo(NOW);
        assertThat(updated.lastCompiledAt()).isEqualTo(BEFORE);
        assertThat(updated.lastCompiledSha256()).isEqualTo("sha");
        verify(repository).save(updated, 3);
    }

    @Test
    void refusesAMissingOrStaleExpectedVersionOnUpdate() {
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.of(stored(3)));
        assertThatThrownBy(() -> useCase.save(ADMIN, new SaveCommand("sinistre", "S", DEFINITION, null)))
                .isInstanceOf(ParcoursConflictException.class);
        assertThatThrownBy(() -> useCase.save(ADMIN, new SaveCommand("sinistre", "S", DEFINITION, 2)))
                .isInstanceOf(ParcoursConflictException.class);
        verify(repository, never()).save(any(), any());
    }

    @Test
    void reportsAConflictWhenTheRepositoryRefusesTheWrite() {
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.empty());
        when(repository.save(any(), any())).thenReturn(false);
        assertThatThrownBy(() -> useCase.save(ADMIN, new SaveCommand("sinistre", "S", DEFINITION, null)))
                .isInstanceOf(ParcoursConflictException.class);
    }

    @Test
    void refusesAnIncoherentDefinitionBeforeWriting() {
        when(repository.findByKey("t1", "sinistre")).thenReturn(Optional.empty());
        ParcoursDefinition broken = new ParcoursDefinition(DEFINITION.statuses(), DEFINITION.allowedDossierStatuses(), null,
                List.of(new ParcoursDefinition.Step("fin", "Fin", ParcoursDefinition.Kind.SET_WORKFLOW_STATUS,
                        Map.of("targetWorkflowStatus", "INCONNU"), null, null, null)));
        assertThatThrownBy(() -> useCase.save(ADMIN, new SaveCommand("sinistre", "S", broken, null)))
                .isInstanceOf(InvalidParcoursException.class);
        verify(repository, never()).save(any(), any());
    }

    @Test
    void deletesWithoutAVersionOrFailsWhenTheKeyIsUnknown() {
        when(repository.delete("t1", "sinistre")).thenReturn(true);
        useCase.delete(ADMIN, "sinistre", null);
        verify(repository).delete("t1", "sinistre");
        verify(repository, never()).deleteIfVersion(anyString(), anyString(), anyInt());

        when(repository.delete("t1", "absent")).thenReturn(false);
        assertThatThrownBy(() -> useCase.delete(ADMIN, "absent", null)).isInstanceOf(ParcoursNotFoundException.class);
    }

    @Test
    void deletesConditionallyOnTheVersionAndTellsNotFoundFromConflict() {
        when(repository.deleteIfVersion("t1", "sinistre", 2)).thenReturn(true);
        useCase.delete(ADMIN, "sinistre", 2);
        verify(repository).deleteIfVersion("t1", "sinistre", 2);
        verify(repository, never()).delete(anyString(), anyString());

        when(repository.deleteIfVersion("t1", "gone", 1)).thenReturn(false);
        when(repository.findByKey("t1", "gone")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> useCase.delete(ADMIN, "gone", 1)).isInstanceOf(ParcoursNotFoundException.class);

        when(repository.deleteIfVersion("t1", "busy", 1)).thenReturn(false);
        when(repository.findByKey("t1", "busy")).thenReturn(Optional.of(stored(5)));
        assertThatThrownBy(() -> useCase.delete(ADMIN, "busy", 1)).isInstanceOf(ParcoursConflictException.class);
    }

    @Test
    void requiresItsCollaborators() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        assertThatThrownBy(() -> new ManageParcoursUseCaseImpl(null, clock, new TenantAdminGuard(), repository, PARSER))
                .hasMessage("tenantId");
        assertThatThrownBy(() -> new ManageParcoursUseCaseImpl("t", null, new TenantAdminGuard(), repository, PARSER)).hasMessage("clock");
        assertThatThrownBy(() -> new ManageParcoursUseCaseImpl("t", clock, null, repository, PARSER)).hasMessage("guard");
        assertThatThrownBy(() -> new ManageParcoursUseCaseImpl("t", clock, new TenantAdminGuard(), null, PARSER)).hasMessage("repository");
    }
}

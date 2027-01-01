package be.myrmacta.domain.workflow.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.model.DossierWorkflowLink;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierWorkflowLinkRepository;
import be.myrmacta.domain.workflow.model.StatusOutcome;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import be.myrmacta.domain.workflow.model.WorkflowTypeConfig;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CompleteWorkflowLinkUseCaseImplTest {

    private static final String TENANT = "tenant_dev";

    private final DossierWorkflowLinkRepository links = mock(DossierWorkflowLinkRepository.class);
    private final DossierRepository dossiers = mock(DossierRepository.class);
    private final WorkflowTypeConfigRepository configs = mock(WorkflowTypeConfigRepository.class);
    private final CompleteWorkflowLinkUseCaseImpl useCase = new CompleteWorkflowLinkUseCaseImpl(links, dossiers, configs);

    private static final WorkflowStatusDefinition OPEN = new WorkflowStatusDefinition("OUVERT", "Ouvert", true, StatusOutcome.NONE);
    private static final WorkflowStatusDefinition DONE =
            new WorkflowStatusDefinition("TERMINE", "Terminé", false, StatusOutcome.COMPLETED);
    private static final WorkflowStatusDefinition REVIEW =
            new WorkflowStatusDefinition("A_VERIFIER", "À vérifier", false, StatusOutcome.NONE);

    private DossierWorkflowLink link(String processInstanceId) {
        DossierWorkflowLink link = new DossierWorkflowLink(UUID.randomUUID(), UUID.randomUUID(), TENANT, processInstanceId,
                "conge", 1, "OUVERT", "manual", Instant.now(), null, null, "alice");
        when(links.findById(link.id())).thenReturn(Optional.of(link));
        return link;
    }

    private void statuses(WorkflowStatusDefinition... statuses) {
        when(configs.findByWorkflowKey(TENANT, "conge")).thenReturn(Optional.of(new WorkflowTypeConfig(UUID.randomUUID(), TENANT,
                "conge", "Congé", List.of(statuses), List.of(DossierStatus.OUVERT), null, List.of())));
    }

    private DossierWorkflowLink saved() {
        ArgumentCaptor<DossierWorkflowLink> captor = ArgumentCaptor.forClass(DossierWorkflowLink.class);
        verify(links).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void theOnlyCompletedStatusIsAppliedAndTheLinkIsClosed() {
        DossierWorkflowLink link = link("proc-1");
        statuses(OPEN, DONE);
        Dossier dossier = mock(Dossier.class);
        Dossier cleared = mock(Dossier.class);
        when(dossier.currentWorkflowLinkId()).thenReturn(link.id());
        when(dossier.withCurrentWorkflowLinkId(org.mockito.ArgumentMatchers.isNull(), any(), any())).thenReturn(cleared);
        when(dossiers.findById(link.dossierId())).thenReturn(Optional.of(dossier));

        useCase.processCompleted(link.id(), "proc-1");

        assertThat(saved().status()).isEqualTo("TERMINE");
        assertThat(saved().endedAt()).isNotNull();
        assertThat(saved().endReason()).isEqualTo("COMPLETED");
        verify(dossiers).save(cleared);
    }

    @Test
    void aStatusPosedDuringTheProcessIsKeptWhenTheLinkIsClosed() {
        DossierWorkflowLink link = link("proc-1");
        statuses(OPEN, DONE, REVIEW);
        when(links.findById(link.id())).thenReturn(Optional.of(link.withStatus("A_VERIFIER", null, null)));
        when(dossiers.findById(link.dossierId())).thenReturn(Optional.empty());

        useCase.processCompleted(link.id(), "proc-1");

        assertThat(saved().status()).isEqualTo("A_VERIFIER");
        assertThat(saved().endedAt()).isNotNull();
        assertThat(saved().endReason()).isEqualTo("COMPLETED");
    }

    @Test
    void theStatusIsKeptWhenSeveralCompletedStatusesMakeTheChoiceAmbiguous() {
        DossierWorkflowLink link = link("proc-1");
        statuses(OPEN, DONE, new WorkflowStatusDefinition("REFUSE", "Refusé", false, StatusOutcome.COMPLETED));
        when(dossiers.findById(link.dossierId())).thenReturn(Optional.empty());

        useCase.processCompleted(link.id(), "proc-1");

        assertThat(saved().status()).isEqualTo("OUVERT");
        assertThat(saved().endedAt()).isNotNull();
    }

    @Test
    void aLinkAlreadyClosedByAStepIsLeftAlone() {
        DossierWorkflowLink link = link("proc-1");
        when(links.findById(link.id())).thenReturn(Optional.of(link.withStatus("ANNULE", Instant.now(), "CANCELLED")));

        useCase.processCompleted(link.id(), "proc-1");

        verify(links, never()).save(any());
    }

    @Test
    void aReservedLinkWaitsForItsConfirmation() {
        DossierWorkflowLink link = link(null);

        useCase.processCompleted(link.id(), "proc-1");

        verify(links, never()).save(any());
    }

    @Test
    void theEndOfAnotherProcessDoesNotCloseTheLink() {
        DossierWorkflowLink link = link("proc-1");

        useCase.processCompleted(link.id(), "proc-2");

        verify(links, never()).save(any());
    }
}

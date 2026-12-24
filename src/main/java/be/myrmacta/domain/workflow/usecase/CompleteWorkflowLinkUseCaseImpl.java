package be.myrmacta.domain.workflow.usecase;

import be.myrmacta.domain.dossier.model.DossierWorkflowLink;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierWorkflowLinkRepository;
import be.myrmacta.domain.workflow.model.StatusOutcome;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import be.myrmacta.domain.workflow.port.in.CompleteWorkflowLinkUseCase;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Registre §190 — un processus terminé ne laisse pas son lien « en cours ». Le statut final est celui que la configuration
 * déclare avec l'issue {@code COMPLETED} s'il n'y en a qu'un ; avec plusieurs (ou aucun), le statut courant reste : choisir
 * au hasard entre « accepté » et « refusé » serait pire que ne rien changer.
 */
public final class CompleteWorkflowLinkUseCaseImpl implements CompleteWorkflowLinkUseCase {

    private final DossierWorkflowLinkRepository linkRepository;
    private final DossierRepository dossierRepository;
    private final WorkflowTypeConfigRepository configRepository;

    public CompleteWorkflowLinkUseCaseImpl(
            DossierWorkflowLinkRepository linkRepository,
            DossierRepository dossierRepository,
            WorkflowTypeConfigRepository configRepository) {
        this.linkRepository = Objects.requireNonNull(linkRepository, "linkRepository");
        this.dossierRepository = Objects.requireNonNull(dossierRepository, "dossierRepository");
        this.configRepository = Objects.requireNonNull(configRepository, "configRepository");
    }

    @Override
    public void processCompleted(UUID linkId, String processInstanceId) {
        DossierWorkflowLink link = linkRepository.findById(linkId).orElse(null);
        if (link == null || link.isTerminated() || !Objects.equals(link.processInstanceId(), processInstanceId)) {
            return;
        }
        List<String> completed = configRepository.findByWorkflowKey(link.tenantId(), link.processDefinitionKey())
                .map(config -> config.statusDefinitions().stream()
                        .filter(status -> status.outcome() == StatusOutcome.COMPLETED)
                        .map(WorkflowStatusDefinition::code)
                        .toList())
                .orElse(List.of());
        String status = completed.size() == 1 ? completed.getFirst() : link.status();
        Instant now = Instant.now();
        linkRepository.save(link.withStatus(status, now, StatusOutcome.COMPLETED.name()));
        dossierRepository.findById(link.dossierId())
                .filter(dossier -> link.id().equals(dossier.currentWorkflowLinkId()))
                .ifPresent(dossier -> dossierRepository.save(dossier.withCurrentWorkflowLinkId(null, "workflow", now)));
    }
}

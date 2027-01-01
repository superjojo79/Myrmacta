package be.myrmacta.domain.workflow.usecase;

import be.myrmacta.domain.dossier.model.DossierWorkflowLink;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierWorkflowLinkRepository;
import be.myrmacta.domain.workflow.model.StatusOutcome;
import be.myrmacta.domain.workflow.model.WorkflowStatusDefinition;
import be.myrmacta.domain.workflow.model.WorkflowTypeConfig;
import be.myrmacta.domain.workflow.port.in.CompleteWorkflowLinkUseCase;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Registre §190 — un processus terminé ne laisse pas son lien « en cours ». Si le lien est encore sur son statut initial,
 * le statut final est celui que la configuration déclare avec l'issue {@code COMPLETED} s'il n'y en a qu'un ; avec
 * plusieurs (ou aucun), le statut courant reste : choisir au hasard entre « accepté » et « refusé » serait pire que ne
 * rien changer. Un statut non initial posé par une étape (par exemple « à vérifier ») est conservé.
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
        WorkflowTypeConfig config = configRepository
                .findByWorkflowKey(link.tenantId(), link.processDefinitionKey())
                .orElse(null);
        String status = link.status();
        if (config != null && Objects.equals(link.status(), config.initialStatusCode())) {
            List<String> completed = config.statusDefinitions().stream()
                    .filter(definition -> definition.outcome() == StatusOutcome.COMPLETED)
                    .map(WorkflowStatusDefinition::code)
                    .toList();
            if (completed.size() == 1) {
                status = completed.getFirst();
            }
        }
        Instant now = Instant.now();
        linkRepository.save(link.withStatus(status, now, StatusOutcome.COMPLETED.name()));
        dossierRepository.findById(link.dossierId())
                .filter(dossier -> link.id().equals(dossier.currentWorkflowLinkId()))
                .ifPresent(dossier -> dossierRepository.save(dossier.withCurrentWorkflowLinkId(null, "workflow", now)));
    }
}

package be.myrmacta.domain.dossier.usecase;

import be.myrmacta.domain.dossier.model.AbortReservedReason;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.dossier.model.DossierWorkflowLink;
import be.myrmacta.domain.dossier.model.DossierWorkflowLinkNotFoundException;
import be.myrmacta.domain.dossier.model.WorkflowAlreadyRunningException;
import be.myrmacta.domain.dossier.port.in.AttachWorkflowUseCase;
import be.myrmacta.domain.dossier.port.in.GetDossierWorkflowHistoryUseCase;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierWorkflowLinkRepository;
import be.myrmacta.domain.shared.PageQuery;
import be.myrmacta.domain.shared.PageResult;
import be.myrmacta.domain.workflow.model.WorkflowTypeConfig;
import be.myrmacta.domain.workflow.model.WorkflowTypeConfigNotFoundException;
import be.myrmacta.domain.workflow.port.in.CompleteWorkflowLinkUseCase;
import be.myrmacta.domain.workflow.port.out.WorkflowEnginePort;
import be.myrmacta.domain.workflow.port.out.WorkflowTypeConfigRepository;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public final class AttachWorkflowUseCaseImpl implements AttachWorkflowUseCase, GetDossierWorkflowHistoryUseCase {

    private final DossierWorkflowLinkRepository linkRepository;
    private final DossierRepository dossierRepository;
    private final WorkflowTypeConfigRepository configRepository;
    private final WorkflowEnginePort workflowEngine;
    private final CompleteWorkflowLinkUseCase completeWorkflowLink;

    public AttachWorkflowUseCaseImpl(
            DossierWorkflowLinkRepository linkRepository,
            DossierRepository dossierRepository,
            WorkflowTypeConfigRepository configRepository,
            WorkflowEnginePort workflowEngine,
            CompleteWorkflowLinkUseCase completeWorkflowLink) {
        this.linkRepository = Objects.requireNonNull(linkRepository, "linkRepository");
        this.dossierRepository = Objects.requireNonNull(dossierRepository, "dossierRepository");
        this.configRepository = Objects.requireNonNull(configRepository, "configRepository");
        this.workflowEngine = Objects.requireNonNull(workflowEngine, "workflowEngine");
        this.completeWorkflowLink = Objects.requireNonNull(completeWorkflowLink, "completeWorkflowLink");
    }

    @Override
    public DossierWorkflowLink reserve(UUID dossierId, String processDefinitionKey, String triggerRef, String startedBy) {
        if (startedBy == null || startedBy.isBlank()) {
            throw new IllegalArgumentException("startedBy is required");
        }
        Dossier dossier = dossierRepository.findById(dossierId)
                .orElseThrow(() -> new DossierNotFoundException("Dossier not found: " + dossierId));
        WorkflowTypeConfig config = configRepository.findByWorkflowKey(dossier.tenantId(), processDefinitionKey)
                .orElseThrow(() -> new WorkflowTypeConfigNotFoundException(
                        "Workflow type config not found: " + processDefinitionKey));
        if (!config.allowsDossierStatus(dossier.status())) {
            throw new IllegalStateException("Dossier status " + dossier.status() + " cannot start " + processDefinitionKey);
        }
        linkRepository.findActiveByDossierId(dossierId)
                .ifPresent(active -> {
                    throw new WorkflowAlreadyRunningException(dossierId);
                });

        DossierWorkflowLink link = new DossierWorkflowLink(
                UUID.randomUUID(),
                dossierId,
                dossier.tenantId(),
                null,
                processDefinitionKey,
                linkRepository.nextSequence(dossierId),
                config.initialStatusCode(),
                triggerRef,
                Instant.now(),
                null,
                null,
                startedBy);
        return linkRepository.save(link);
    }

    @Override
    public DossierWorkflowLink reserveOrResume(UUID dossierId, String processDefinitionKey, String triggerRef, String startedBy) {
        return linkRepository.findReservedByDossierAndProcess(dossierId, processDefinitionKey)
                .or(() -> linkRepository.findActiveByDossierId(dossierId)
                        .filter(link -> processDefinitionKey.equals(link.processDefinitionKey())))
                .orElseGet(() -> reserve(dossierId, processDefinitionKey, triggerRef, startedBy));
    }

    @Override
    public void confirmStarted(UUID linkId, String processInstanceId) {
        DossierWorkflowLink link = linkRepository.findById(linkId)
                .orElseThrow(() -> new DossierWorkflowLinkNotFoundException("Workflow link not found: " + linkId));
        DossierWorkflowLink confirmed = linkRepository.save(link.withProcessInstance(processInstanceId));
        if (confirmed.isTerminated()) {
            return; // clos par une étape pendant le démarrage : ce n'est plus le parcours courant du dossier
        }
        Dossier dossier = dossierRepository.findById(confirmed.dossierId())
                .orElseThrow(() -> new DossierNotFoundException("Dossier not found: " + confirmed.dossierId()));
        dossierRepository.save(dossier.withCurrentWorkflowLinkId(confirmed.id(), "workflow", Instant.now()));
        // Un processus sans tâche se termine pendant son démarrage, avant que le lien ne le connaisse (registre §190).
        if (workflowEngine.hasCompletedNormally(processInstanceId)) {
            completeWorkflowLink.processCompleted(linkId, processInstanceId);
        }
    }

    @Override
    public void abortReserved(UUID linkId, AbortReservedReason reason) {
        DossierWorkflowLink link = linkRepository.findById(linkId)
                .orElseThrow(() -> new DossierWorkflowLinkNotFoundException("Workflow link not found: " + linkId));
        DossierWorkflowLink aborted = linkRepository.save(link.abort(reason, Instant.now()));
        Dossier dossier = dossierRepository.findById(aborted.dossierId())
                .orElseThrow(() -> new DossierNotFoundException("Dossier not found: " + aborted.dossierId()));
        if (aborted.id().equals(dossier.currentWorkflowLinkId())) {
            dossierRepository.save(dossier.withCurrentWorkflowLinkId(null, "workflow", Instant.now()));
        }
    }

    @Override
    public PageResult<DossierWorkflowLink> getHistory(UUID dossierId, PageQuery query) {
        return linkRepository.pageByDossierId(dossierId, query);
    }

    @Override
    public Optional<DossierWorkflowLink> latest(UUID dossierId) {
        return linkRepository.findActiveByDossierId(dossierId).or(() -> {
            var all = linkRepository.findByDossierIdOrderBySequence(dossierId);
            return all.isEmpty() ? Optional.empty() : Optional.of(all.get(all.size() - 1));
        });
    }
}

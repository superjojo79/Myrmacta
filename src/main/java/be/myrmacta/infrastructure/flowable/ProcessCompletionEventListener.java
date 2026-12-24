package be.myrmacta.infrastructure.flowable;

import be.myrmacta.domain.workflow.WorkflowVariables;
import be.myrmacta.domain.workflow.port.in.CompleteWorkflowLinkUseCase;
import java.util.Objects;
import java.util.UUID;
import org.flowable.common.engine.api.delegate.event.FlowableEngineEntityEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEngineEventType;
import org.flowable.common.engine.api.delegate.event.FlowableEvent;
import org.flowable.common.engine.api.delegate.event.FlowableEventListener;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * Registre §190 — à la fin normale d'un processus, clôt le lien dossier/workflow resté ouvert. Seul le processus racine
 * compte ; une annulation, une fin en erreur ou par « terminate » émet un autre événement et n'est pas traitée ici.
 */
@Component
public class ProcessCompletionEventListener implements FlowableEventListener {

    private final CompleteWorkflowLinkUseCase completeWorkflowLink;

    ProcessCompletionEventListener(@Lazy CompleteWorkflowLinkUseCase completeWorkflowLink) {
        this.completeWorkflowLink = Objects.requireNonNull(completeWorkflowLink, "completeWorkflowLink");
    }

    @Override
    public void onEvent(FlowableEvent event) {
        if (event.getType() != FlowableEngineEventType.PROCESS_COMPLETED
                || !(event instanceof FlowableEngineEntityEvent entityEvent)
                || !(entityEvent.getEntity() instanceof ExecutionEntity execution)
                || execution.getSuperExecutionId() != null) {
            return;
        }
        Object linkId = execution.getVariable(WorkflowVariables.DOSSIER_WORKFLOW_LINK_ID);
        if (linkId != null) {
            completeWorkflowLink.processCompleted(UUID.fromString(linkId.toString()), execution.getProcessInstanceId());
        }
    }

    /** Un lien laissé ouvert serait une donnée fausse : la tâche qui termine le processus est refusée avec lui. */
    @Override
    public boolean isFailOnException() {
        return true;
    }

    @Override
    public boolean isFireOnTransactionLifecycleEvent() {
        return false;
    }

    @Override
    public String getOnTransaction() {
        return null;
    }
}

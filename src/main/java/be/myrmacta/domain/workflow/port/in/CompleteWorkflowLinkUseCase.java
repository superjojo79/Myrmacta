package be.myrmacta.domain.workflow.port.in;

import java.util.UUID;

public interface CompleteWorkflowLinkUseCase {

    /**
     * Le processus {@code processInstanceId} du lien est arrivé à son terme : le lien se clôt s'il est encore ouvert
     * (registre §190). Sans effet pour un lien inconnu, déjà clos, pas encore confirmé ou d'un autre processus.
     */
    void processCompleted(UUID linkId, String processInstanceId);
}

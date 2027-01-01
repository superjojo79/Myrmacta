package be.myrmacta.domain.dossier.port.in;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.DossierElement;
import be.myrmacta.domain.dossier.model.ElementType;
import java.util.Map;
import java.util.UUID;

public interface AddDossierElementUseCase {

    DossierElement add(AddCommand command, AccessContext ctx);

    /**
     * TODO §200 (D-OVERLAY-PIECES) — ajoute un élément sous un identifiant imposé par l'appelant (reprise idempotente
     * d'un dépôt d'overlay : le même appel rejoué retrouve le même identifiant, donc la même ligne). Mêmes contrôles
     * et mêmes effets que {@link #add(AddCommand, AccessContext)}.
     */
    DossierElement addWithId(AddCommand command, AccessContext ctx, UUID elementId);

    record AddCommand(
            UUID dossierId,
            ElementType type,
            String label,
            String storageRef,
            Map<String, Object> metadata,
            String addedBy,
            String workflowStepId) {}
}

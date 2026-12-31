package be.myrmacta.domain.overlay.port.in;

import be.myrmacta.domain.dossier.model.DossierElement;
import be.myrmacta.domain.overlay.model.OverlayDeposit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * TODO §200 (D-OVERLAY-PIECES) — reprend les pièces déposées dans la zone de transit d'un appel d'overlay comme pièces
 * du dossier (éléments {@code ATTACHMENT}), toutes ou aucune.
 */
public interface RetrieveOverlayPiecesUseCase {

    /**
     * Reprend toutes les pièces du command dans le dossier désigné, ou aucune : une pièce refusée, une panne de
     * stockage ou d'écriture échoue l'appel entier, sans rien conserver. Un rejeu de la même identité d'appel ne crée
     * aucun doublon (les pièces déjà reprises sont rendues telles quelles). Rend les éléments du dossier, dans l'ordre
     * des dépôts.
     */
    List<DossierElement> retrieve(RetrieveCommand command);

    record RetrieveCommand(
            UUID dossierId,
            String processInstanceId,
            String executionId,
            String activityId,
            String overlayId,
            List<OverlayDeposit> deposits) {

        public RetrieveCommand {
            Objects.requireNonNull(dossierId, "dossierId");
            Objects.requireNonNull(processInstanceId, "processInstanceId");
            Objects.requireNonNull(executionId, "executionId");
            Objects.requireNonNull(activityId, "activityId");
            Objects.requireNonNull(overlayId, "overlayId");
            deposits = List.copyOf(Objects.requireNonNull(deposits, "deposits"));
        }
    }
}

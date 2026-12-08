package be.myrmacta.domain.overlay.model;

import java.util.List;

/**
 * TODO §163 (D-OVERLAY-HOST-API) — sortie d'un appel terminé normalement : le résultat de l'overlay (petit, lu comme du
 * JSON par l'appelant) et les pièces déposées. Un appel interrompu, refusé ou en échec ne rend jamais de dépôt.
 */
public record OverlayResult(byte[] result, List<OverlayDeposit> deposits) {

    public OverlayResult {
        result = result.clone();
        deposits = List.copyOf(deposits);
    }

    @Override
    public byte[] result() {
        return result.clone();
    }
}

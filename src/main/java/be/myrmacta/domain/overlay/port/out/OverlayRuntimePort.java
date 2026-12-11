package be.myrmacta.domain.overlay.port.out;

import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.model.OverlayResult;
import java.util.List;
import java.util.Optional;

/**
 * TODO §163 (D-OVERLAY-RUNTIME) — exécution d'un overlay installé. Chaque appel a sa propre instance (aucun état entre
 * deux appels), sa mémoire, son délai et ses dépôts bornés ; il rend un {@link OverlayResult} ou lève un
 * {@link be.myrmacta.domain.overlay.model.OverlayFailure}.
 */
public interface OverlayRuntimePort {

    /** Appelle l'overlay installé sous {@code overlayId} avec {@code input} ; ne rend jamais de dépôt en cas d'échec. */
    OverlayResult invoke(String overlayId, byte[] input);

    Optional<OverlayManifest> manifest(String overlayId);

    /** Manifestes des overlays installés, triés par identifiant. */
    List<OverlayManifest> installed();
}

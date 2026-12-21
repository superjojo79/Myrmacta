package be.myrmacta.domain.overlay.port.in;

import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.model.OverlayRescan;
import be.myrmacta.domain.overlay.model.OverlayRevocations;
import java.util.List;

/**
 * TODO §163 (D-OVERLAY-ADMIN) — administration des overlays installés : lister, relire le répertoire, retirer, révoquer. Les
 * clés de confiance restent celles de la configuration ; aucune opération ne reçoit de paquet.
 */
public interface ManageOverlaysUseCase {

    /** Vue d'ensemble : l'instance a-t-elle les overlays activés, lesquels sont chargés, quelles révocations. */
    Overview overview();

    /** @throws OverlaysDisabledException si les overlays sont désactivés */
    OverlayRescan rescan();

    /**
     * Retire un overlay chargé de la mémoire.
     *
     * @throws OverlaysDisabledException si les overlays sont désactivés
     * @throws OverlayNotFoundException si aucun overlay de cet identifiant n'est chargé
     * @throws IllegalArgumentException si l'identifiant est mal formé
     */
    void unload(String overlayId);

    /**
     * Révoque une empreinte de module (persistée) et retire de la mémoire les overlays qui l'ont ; rend leurs identifiants.
     *
     * @throws IllegalArgumentException si ce n'est pas un SHA-256 en 64 hexadécimaux minuscules
     */
    List<String> revokeHash(String sha256);

    /**
     * Révoque une clé du magasin de confiance (persistée) et retire de la mémoire les overlays qu'elle a signés.
     *
     * @throws IllegalArgumentException si l'identifiant n'est pas celui d'une clé de confiance de l'instance
     */
    List<String> revokeKey(String keyId);

    record Overview(boolean enabled, List<OverlayManifest> installed, OverlayRevocations revoked) {}

    /** Les overlays sont désactivés sur cette instance. */
    final class OverlaysDisabledException extends RuntimeException {
        public OverlaysDisabledException() {
            super("overlays are disabled on this instance", null, false, false);
        }
    }

    /** Le répertoire d'overlays est illisible : rien n'a été retiré. */
    final class OverlayDirectoryUnavailableException extends RuntimeException {
        public OverlayDirectoryUnavailableException() {
            super("overlay directory is unavailable", null, false, false);
        }
    }

    /** Aucun overlay chargé sous cet identifiant. */
    final class OverlayNotFoundException extends RuntimeException {
        public OverlayNotFoundException() {
            super("overlay not loaded", null, false, false);
        }
    }
}

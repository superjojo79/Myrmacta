package be.myrmacta.domain.overlay.port.out;

import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.model.OverlayRescan;
import java.util.List;
import java.util.Set;

/**
 * TODO §163 (D-OVERLAY-ADMIN) — opérations d'installation à chaud sur le répertoire configuré de l'instance. Rien n'arrive
 * par la requête que des identifiants et des empreintes : le paquet vient toujours du répertoire de l'opérateur, jamais de
 * l'appelant, et seule une clé de la configuration peut le signer.
 */
public interface OverlayAdminPort {

    /** Faux si {@code app.overlays.enabled} est faux : aucune opération n'est alors possible. */
    boolean enabled();

    List<OverlayManifest> installed();

    /** Identifiants des clés du magasin de confiance de l'instance. */
    Set<String> trustedKeyIds();

    /** Révocations de la configuration (hors celles de l'administration). */
    Set<String> configuredRevokedKeys();

    Set<String> configuredRevokedHashes();

    /**
     * Relit le répertoire : charge les paquets nouveaux et valides, retire ceux qui ont disparu ou ne passent plus la
     * vérification (révoqués par exemple). Un overlay chargé n'est jamais remplacé en place.
     */
    OverlayRescan rescan();

    /** Retire de la mémoire ; rend faux si l'overlay n'est pas chargé. Un rescan le rechargerait si son paquet est resté. */
    boolean unload(String overlayId);

    /** Retire de la mémoire tout overlay signé par cette clé ; rend les identifiants retirés. */
    List<String> unloadSignedBy(String keyId);

    /** Retire de la mémoire tout overlay dont le module a cette empreinte ; rend les identifiants retirés. */
    List<String> unloadWithHash(String sha256);
}

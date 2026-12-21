package be.myrmacta.domain.overlay.port.out;

import java.util.Set;

/**
 * TODO §163 (D-OVERLAY-ADMIN) — révocations posées par l'administration, persistées pour survivre au redémarrage ; elles
 * s'ajoutent à celles de la configuration ({@code app.overlays.revoked-*}). On n'y retire rien : lever une révocation se
 * fait en base, à la main, jamais par une requête.
 */
public interface OverlayRevocationStore {

    /** Identifiants de clés révoquées. */
    Set<String> keys();

    /** Empreintes SHA-256 (64 hexadécimaux minuscules) de modules révoqués. */
    Set<String> hashes();

    /** Sans effet si déjà révoquée. */
    void addKey(String keyId);

    /** Sans effet si déjà révoquée. */
    void addHash(String sha256);
}

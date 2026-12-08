package be.myrmacta.infrastructure.overlay;

/**
 * TODO §163 (D-OVERLAY-PACKAGE) — les trois fichiers d'un paquet d'overlay avant vérification : {@code overlay.json} (manifeste),
 * {@code overlay.wasm} (module) et {@code overlay.sig} (signature Ed25519 brute de 64 octets, calculée sur les octets du
 * manifeste ; le manifeste porte l'empreinte du module, la signature couvre donc le module).
 */
public record OverlayPackage(byte[] manifest, byte[] wasm, byte[] signature) {}

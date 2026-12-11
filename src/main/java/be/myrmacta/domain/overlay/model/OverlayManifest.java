package be.myrmacta.domain.overlay.model;

import java.util.regex.Pattern;

/**
 * TODO §163 (D-OVERLAY-PACKAGE) — manifeste signé d'un overlay.
 *
 * @param id          identifiant stable, {@code [a-z][a-z0-9-]{1,63}}
 * @param version     version sémantique {@code X.Y.Z[-préversion]}
 * @param apiVersion  version de l'API hôte visée (seule la 1 existe)
 * @param signer      identifiant de la clé du signataire, qui doit figurer dans le magasin de confiance de l'instance
 * @param wasmSha256  empreinte SHA-256 du module, en hexadécimal minuscule : la signature couvre le module par elle
 * @param description texte libre d'au plus 200 caractères (peut être vide)
 * @param limits      plafonds demandés pour un appel
 */
public record OverlayManifest(
        String id, String version, int apiVersion, String signer, String wasmSha256, String description, OverlayLimits limits) {

    /** Version de l'API hôte que cette version de Myrmacta fournit. */
    public static final int HOST_API_VERSION = 1;

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{1,63}");
    private static final Pattern SEMVER = Pattern.compile(
            "(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)(-[0-9A-Za-z]+(\\.[0-9A-Za-z]+)*)?");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern SIGNER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private static final int MAX_DESCRIPTION = 200;

    public OverlayManifest {
        if (id == null || !ID.matcher(id).matches()) {
            throw new IllegalArgumentException("id must match [a-z][a-z0-9-]{1,63}");
        }
        if (version == null || version.length() > 64 || !SEMVER.matcher(version).matches()) {
            throw new IllegalArgumentException("version must be a semantic version X.Y.Z");
        }
        if (apiVersion != HOST_API_VERSION) {
            throw new IllegalArgumentException("apiVersion must be " + HOST_API_VERSION);
        }
        if (signer == null || !SIGNER.matcher(signer).matches()) {
            throw new IllegalArgumentException("signer must be a key identifier");
        }
        if (wasmSha256 == null || !SHA256.matcher(wasmSha256).matches()) {
            throw new IllegalArgumentException("wasmSha256 must be 64 lowercase hexadecimal characters");
        }
        description = description == null ? "" : description;
        if (description.length() > MAX_DESCRIPTION) {
            throw new IllegalArgumentException("description must be at most " + MAX_DESCRIPTION + " characters");
        }
        if (limits == null) {
            throw new IllegalArgumentException("limits are required");
        }
    }
}

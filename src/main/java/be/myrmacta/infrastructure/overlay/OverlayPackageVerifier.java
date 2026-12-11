package be.myrmacta.infrastructure.overlay;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * TODO §163 (D-OVERLAY-TRUST) — vérifie un paquet d'overlay avant tout chargement : tailles bornées, signature Ed25519 d'une
 * clé du magasin de confiance de l'instance (clé non révoquée ; la signature couvre un préfixe de domaine puis le manifeste), manifeste strict (champs connus, sans doublon), signataire
 * du manifeste égal à la clé qui a signé, empreinte du module égale à celle du manifeste et non révoquée, plafonds sous
 * le plafond de l'opérateur. La signature dit qui assume le code ; elle ne le confine pas (le confinement est le rôle du runtime).
 *
 * <p>Le manifeste n'est lu qu'après la vérification de la signature : un manifeste non signé n'atteint pas l'analyseur JSON.
 */
public final class OverlayPackageVerifier {

    /** Taille maximale d'un manifeste, en octets. */
    public static final int MAX_MANIFEST_BYTES = 16 * 1024;

    private static final int SIGNATURE_BYTES = 64;
    /** Séparation de domaine : la signature d'un manifeste ne peut pas être celle d'un autre message signé par la même clé. */
    private static final byte[] DOMAIN = "myrmacta-overlay-v1\0".getBytes(StandardCharsets.UTF_8);
    private static final Set<String> MANIFEST_FIELDS =
            Set.of("id", "version", "apiVersion", "signer", "wasmSha256", "description", "limits");
    private static final Set<String> LIMIT_FIELDS =
            Set.of("memoryPages", "timeoutMillis", "maxInputBytes", "maxDeposits", "maxDepositBytes", "maxResultBytes");

    private final Map<String, PublicKey> trustedKeys;
    private final Set<String> revokedKeys;
    private final Set<String> revokedHashes;
    private final OverlayLimits ceiling;
    private final int maxModuleBytes;
    private final ObjectMapper json = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    public OverlayPackageVerifier(
            Map<String, PublicKey> trustedKeys, Set<String> revokedKeys, Set<String> revokedHashes, OverlayLimits ceiling, int maxModuleBytes) {
        Set<java.nio.ByteBuffer> seen = new java.util.HashSet<>();
        for (PublicKey key : trustedKeys.values()) {
            if (!seen.add(java.nio.ByteBuffer.wrap(key.getEncoded()))) {
                throw new IllegalArgumentException("the same public key is registered under two identifiers");
            }
        }
        this.trustedKeys = new java.util.TreeMap<>(trustedKeys);
        this.revokedKeys = Set.copyOf(revokedKeys);
        this.revokedHashes = Set.copyOf(revokedHashes);
        this.ceiling = ceiling;
        this.maxModuleBytes = maxModuleBytes;
    }

    /** Cause du refus d'un paquet ; le message est fixe et ne recopie rien du paquet. */
    public static final class Rejection extends RuntimeException {

        /** Raison du refus. */
        public enum Code {
            MODULE_TOO_LARGE,
            SIGNATURE_INVALID,
            KEY_REVOKED,
            MANIFEST_INVALID,
            SIGNER_MISMATCH,
            HASH_MISMATCH,
            HASH_REVOKED,
            LIMITS_ABOVE_CEILING
        }

        private final Code code;

        Rejection(Code code) {
            super("overlay package rejected: " + code);
            this.code = code;
        }

        public Code code() {
            return code;
        }
    }

    public VerifiedOverlay verify(OverlayPackage pkg) {
        if (pkg.wasm().length > maxModuleBytes) {
            throw new Rejection(Rejection.Code.MODULE_TOO_LARGE);
        }
        if (pkg.manifest().length > MAX_MANIFEST_BYTES) {
            throw new Rejection(Rejection.Code.MANIFEST_INVALID);
        }
        String signingKey = findSigningKey(pkg);
        OverlayManifest manifest = parse(pkg.manifest());
        if (!manifest.signer().equals(signingKey)) {
            throw new Rejection(Rejection.Code.SIGNER_MISMATCH);
        }
        if (!manifest.wasmSha256().equals(sha256(pkg.wasm()))) {
            throw new Rejection(Rejection.Code.HASH_MISMATCH);
        }
        if (revokedHashes.contains(manifest.wasmSha256())) {
            throw new Rejection(Rejection.Code.HASH_REVOKED);
        }
        if (!manifest.limits().isWithin(ceiling)) {
            throw new Rejection(Rejection.Code.LIMITS_ABOVE_CEILING);
        }
        return new VerifiedOverlay(manifest, pkg.wasm().clone());
    }

    private String findSigningKey(OverlayPackage pkg) {
        if (pkg.signature().length != SIGNATURE_BYTES) {
            throw new Rejection(Rejection.Code.SIGNATURE_INVALID);
        }
        for (Map.Entry<String, PublicKey> key : trustedKeys.entrySet()) {
            if (!revokedKeys.contains(key.getKey()) && verifies(key.getValue(), pkg.manifest(), pkg.signature())) {
                return key.getKey();
            }
        }
        // Une clé révoquée n'installe rien, mais on dit pourquoi : la signature est valide, c'est la confiance qui est retirée.
        for (Map.Entry<String, PublicKey> key : trustedKeys.entrySet()) {
            if (revokedKeys.contains(key.getKey()) && verifies(key.getValue(), pkg.manifest(), pkg.signature())) {
                throw new Rejection(Rejection.Code.KEY_REVOKED);
            }
        }
        throw new Rejection(Rejection.Code.SIGNATURE_INVALID);
    }

    /** Octets réellement signés : préfixe de domaine puis manifeste. Les outils de signature doivent signer exactement ceci. */
    public static byte[] signedMessage(byte[] manifest) {
        byte[] message = java.util.Arrays.copyOf(DOMAIN, DOMAIN.length + manifest.length);
        System.arraycopy(manifest, 0, message, DOMAIN.length, manifest.length);
        return message;
    }

    private static boolean verifies(PublicKey key, byte[] manifest, byte[] signature) {
        try {
            Signature s = Signature.getInstance("Ed25519");
            s.initVerify(key);
            s.update(signedMessage(manifest));
            return s.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private OverlayManifest parse(byte[] bytes) {
        try {
            JsonNode root = json.readTree(new String(bytes, StandardCharsets.UTF_8));
            if (root == null || !root.isObject() || !fieldsAreKnown(root, MANIFEST_FIELDS)) {
                throw new Rejection(Rejection.Code.MANIFEST_INVALID);
            }
            return new OverlayManifest(
                    text(root, "id"),
                    text(root, "version"),
                    integer(root, "apiVersion"),
                    text(root, "signer"),
                    text(root, "wasmSha256"),
                    root.has("description") ? text(root, "description") : "",
                    root.has("limits") ? limits(root.get("limits")) : OverlayLimits.DEFAULTS);
        } catch (RuntimeException e) {
            if (e instanceof Rejection r) {
                throw r;
            }
            throw new Rejection(Rejection.Code.MANIFEST_INVALID);
        }
    }

    private static OverlayLimits limits(JsonNode node) {
        if (!node.isObject() || !fieldsAreKnown(node, LIMIT_FIELDS) || node.size() != LIMIT_FIELDS.size()) {
            throw new Rejection(Rejection.Code.MANIFEST_INVALID);
        }
        return new OverlayLimits(
                integer(node, "memoryPages"),
                number(node, "timeoutMillis"),
                integer(node, "maxInputBytes"),
                integer(node, "maxDeposits"),
                number(node, "maxDepositBytes"),
                integer(node, "maxResultBytes"));
    }

    private static boolean fieldsAreKnown(JsonNode node, Set<String> known) {
        for (String name : node.propertyNames()) {
            if (!known.contains(name)) {
                return false;
            }
        }
        return true;
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || !v.isString()) {
            throw new Rejection(Rejection.Code.MANIFEST_INVALID);
        }
        return v.asString();
    }

    private static int integer(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || !v.isInt()) {
            throw new Rejection(Rejection.Code.MANIFEST_INVALID);
        }
        return v.intValue();
    }

    private static long number(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || !v.canConvertToLong() || !v.isIntegralNumber()) {
            throw new Rejection(Rejection.Code.MANIFEST_INVALID);
        }
        return v.longValue();
    }

    static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}

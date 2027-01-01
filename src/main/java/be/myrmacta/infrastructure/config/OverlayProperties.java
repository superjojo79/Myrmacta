package be.myrmacta.infrastructure.config;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * TODO §163 (D-OVERLAY-TRUST, D-OVERLAY-LIMITS) — overlays WebAssembly signés. Désactivés par défaut : aucun répertoire lu,
 * aucun module chargé. Activés, ils exigent un répertoire et au moins une clé de confiance (Ed25519, X.509 en base64) ;
 * la configuration est de l'instance (une instance par tenant, n° 13), jamais choisie par une requête. {@code revoked-keys}
 * et {@code revoked-hashes} refusent un signataire ou un module déjà installé ailleurs ; les {@code ceiling-*} sont le
 * plafond au-dessus duquel un manifeste est refusé.
 */
@ConfigurationProperties(prefix = "app.overlays")
public record OverlayProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("") String directory,
        @DefaultValue List<TrustedKey> trustedKeys,
        @DefaultValue List<String> revokedKeys,
        @DefaultValue List<String> revokedHashes,
        @DefaultValue("2") int maxConcurrent,
        @DefaultValue("1") int maxConcurrentPerOverlay,
        @DefaultValue("8388608") int maxModuleBytes,
        @DefaultValue("1024") int ceilingMemoryPages,
        @DefaultValue("10000") long ceilingTimeoutMillis,
        @DefaultValue("16777216") int ceilingMaxInputBytes,
        @DefaultValue("200") int ceilingMaxDeposits,
        @DefaultValue("67108864") long ceilingMaxDepositBytes,
        @DefaultValue("65536") int ceilingMaxResultBytes,
        @DefaultValue({"application/json"}) List<String> extraPieceContentTypes) {

    /** Clé de confiance : identifiant que porte le manifeste, clé publique Ed25519 (X.509, base64). */
    public record TrustedKey(String id, String publicKey) {}

    private static final int MAX_MODULE_BYTES_CEILING = 32 * 1024 * 1024;

    @ConstructorBinding
    public OverlayProperties {
        directory = directory == null ? "" : directory.strip();
        trustedKeys = trustedKeys == null ? List.of() : List.copyOf(trustedKeys);
        revokedKeys = revokedKeys == null ? List.of() : revokedKeys.stream().map(k -> k == null ? "" : k.strip()).toList();
        if (revokedKeys.stream().anyMatch(String::isEmpty)) {
            throw new IllegalArgumentException("app.overlays.revoked-keys: identifiers must not be blank");
        }
        // Un identifiant révoqué qui n'est pas une clé de confiance ne révoquerait rien (coquille) : refus au démarrage.
        java.util.Set<String> trustedIds = trustedKeys.stream().map(TrustedKey::id).collect(java.util.stream.Collectors.toSet());
        if (!trustedIds.containsAll(revokedKeys)) {
            throw new IllegalArgumentException("app.overlays.revoked-keys: each identifier must be one of app.overlays.trusted-keys");
        }
        // Une empreinte révoquée mal écrite ne révoquerait rien, en silence : on normalise (minuscules) et on refuse le reste.
        revokedHashes = revokedHashes == null ? List.of() : revokedHashes.stream().map(h -> h == null ? "" : h.strip().toLowerCase(java.util.Locale.ROOT)).toList();
        if (revokedHashes.stream().anyMatch(h -> !h.matches("[0-9a-f]{64}"))) {
            throw new IllegalArgumentException("app.overlays.revoked-hashes: each entry must be a SHA-256 in 64 hexadecimal characters");
        }
        extraPieceContentTypes = extraPieceContentTypes == null
                ? List.of()
                : extraPieceContentTypes.stream()
                        .map(t -> t == null ? "" : t.strip().toLowerCase(java.util.Locale.ROOT))
                        .distinct()
                        .toList();
        if (extraPieceContentTypes.stream().anyMatch(String::isEmpty)) {
            throw new IllegalArgumentException("app.overlays.extra-piece-content-types: entries must not be blank");
        }
        if (maxConcurrent < 1 || maxConcurrent > 64) {
            throw new IllegalArgumentException("app.overlays.max-concurrent must be between 1 and 64");
        }
        if (maxConcurrentPerOverlay < 1 || maxConcurrentPerOverlay > 64) {
            throw new IllegalArgumentException("app.overlays.max-concurrent-per-overlay must be between 1 and 64");
        }
        if (maxModuleBytes < 1 || maxModuleBytes > MAX_MODULE_BYTES_CEILING) {
            throw new IllegalArgumentException("app.overlays.max-module-bytes must be between 1 and " + MAX_MODULE_BYTES_CEILING);
        }
        ceiling(ceilingMemoryPages, ceilingTimeoutMillis, ceilingMaxInputBytes, ceilingMaxDeposits, ceilingMaxDepositBytes, ceilingMaxResultBytes);
        if (enabled) {
            if (directory.isEmpty()) {
                throw new IllegalArgumentException("app.overlays.directory is required when app.overlays.enabled=true");
            }
            if (trustedKeys.isEmpty()) {
                throw new IllegalArgumentException("app.overlays.trusted-keys needs at least one key when app.overlays.enabled=true");
            }
        }
    }

    /** Constructeur sans surcharge : type supplémentaire par défaut {@code application/json}. */
    public OverlayProperties(
            boolean enabled,
            String directory,
            List<TrustedKey> trustedKeys,
            List<String> revokedKeys,
            List<String> revokedHashes,
            int maxConcurrent,
            int maxConcurrentPerOverlay,
            int maxModuleBytes,
            int ceilingMemoryPages,
            long ceilingTimeoutMillis,
            int ceilingMaxInputBytes,
            int ceilingMaxDeposits,
            long ceilingMaxDepositBytes,
            int ceilingMaxResultBytes) {
        this(enabled, directory, trustedKeys, revokedKeys, revokedHashes, maxConcurrent, maxConcurrentPerOverlay,
                maxModuleBytes, ceilingMemoryPages, ceilingTimeoutMillis, ceilingMaxInputBytes, ceilingMaxDeposits,
                ceilingMaxDepositBytes, ceilingMaxResultBytes, List.of("application/json"));
    }

    private static OverlayLimits ceiling(int pages, long timeout, int in, int deposits, long depositBytes, int result) {
        try {
            return new OverlayLimits(pages, timeout, in, deposits, depositBytes, result);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("app.overlays.ceiling-*: " + e.getMessage());
        }
    }

    public OverlayLimits ceiling() {
        return ceiling(ceilingMemoryPages, ceilingTimeoutMillis, ceilingMaxInputBytes, ceilingMaxDeposits, ceilingMaxDepositBytes, ceilingMaxResultBytes);
    }

    /** Clés de confiance décodées ; une clé illisible ou en double refuse le démarrage. */
    public Map<String, PublicKey> publicKeys() {
        Map<String, PublicKey> keys = new HashMap<>();
        for (TrustedKey k : trustedKeys) {
            if (k.id() == null || k.publicKey() == null || keys.containsKey(k.id())) {
                throw new IllegalArgumentException("app.overlays.trusted-keys: identifier and public key are required, identifiers are unique");
            }
            try {
                keys.put(k.id(), KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(k.publicKey().strip()))));
            } catch (GeneralSecurityException | IllegalArgumentException e) {
                throw new IllegalArgumentException("app.overlays.trusted-keys: key '" + k.id() + "' is not an Ed25519 X.509 public key in base64");
            }
        }
        return keys;
    }

    public Set<String> revokedKeySet() {
        return Set.copyOf(revokedKeys);
    }

    public Set<String> revokedHashSet() {
        return Set.copyOf(revokedHashes);
    }
}

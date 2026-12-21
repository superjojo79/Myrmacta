package be.myrmacta.domain.promotion.model;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * TODO §83 (D4) — bundle de configuration versionné. Sans secret (D-PROMO-SECRETS). {@code formatVersion} : seuls les formats
 * connus de l'instance sont acceptés (D-PROMO-FORMAT). TODO §117 (D-PROMO-FORMAT2) — l'export écrit le format 2, l'import lit 1 et 2 ;
 * un bundle de format 1 ne porte que les artefacts de la première tranche.
 * §159 (D-PROMO-PARAMS2) — l'export écrit le format 3 : les BPMN, DMN et templates y portent des {@code {{paramètres}}} et des
 * références {@code {{connector:NOM}}} ; une instance qui ne lit que le format 2 refuse un tel bundle plutôt que de les prendre pour du texte.
 */
public record ConfigurationBundle(
        int formatVersion, Instant generatedAt, String sourceLabel, String appVersion, List<BundleEntry> entries,
        List<OverlayRequirement> requiredOverlays) {

    /** Format écrit par défaut par l'export : celui des instances qui ne connaissent pas l'interface applicative. */
    public static final int FORMAT_VERSION = 3;
    /**
     * Format le plus récent que cette instance lit ; 4 = le bundle porte l'interface applicative ({@code UI_APP}) ; 5 = il peut
     * déclarer les overlays dont il dépend (§163, D-OVERLAY-REQUIRES).
     */
    public static final int MAX_FORMAT_VERSION = 5;
    /** Format que l'export écrit quand le bundle porte une interface : il ne monte pas au 5, que seul un bundle d'exigences utilise. */
    public static final int UI_FORMAT_VERSION = 4;
    public static final int MIN_FORMAT_VERSION = 1;
    public static final int MAX_ENTRIES = 2000;
    /**
     * TODO §117 (D-PROMO-TEMPLATE, revue de clôture #279 M3) — 12 Mio : un template actif peut peser 5 Mio de HTML, que l'encodage
     * JSON (guillemets et sauts de ligne échappés) peut doubler. Le total du bundle reste borné à 50 Mio.
     */
    public static final int MAX_ENTRY_BYTES = 12 * 1024 * 1024;
    public static final long MAX_TOTAL_BYTES = 50L * 1024 * 1024;
    public static final int MAX_LABEL_CHARS = 200;

    /** Bundle sans exigence d'overlay (tous les formats antérieurs au 5). */
    public ConfigurationBundle(int formatVersion, Instant generatedAt, String sourceLabel, String appVersion, List<BundleEntry> entries) {
        this(formatVersion, generatedAt, sourceLabel, appVersion, entries, List.of());
    }

    public ConfigurationBundle {
        Objects.requireNonNull(generatedAt, "generatedAt");
        entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
        requiredOverlays = List.copyOf(Objects.requireNonNull(requiredOverlays, "requiredOverlays"));
        sourceLabel = sourceLabel == null ? "" : sourceLabel.strip();
        appVersion = appVersion == null ? "" : appVersion.strip();
        requireReadable(formatVersion);
        if (sourceLabel.length() > MAX_LABEL_CHARS || appVersion.length() > MAX_LABEL_CHARS) {
            throw new InvalidBundleException("bundle labels are limited to " + MAX_LABEL_CHARS + " characters");
        }
        if (entries.size() > MAX_ENTRIES) {
            throw new InvalidBundleException("a bundle holds at most " + MAX_ENTRIES + " artifacts");
        }
        if (entries.stream().filter(e -> e.type() == ArtifactType.UI_APP).count() > UiAppFiles.MAX_APPS) {
            throw new InvalidBundleException("a bundle holds at most " + UiAppFiles.MAX_APPS + " interfaces");
        }
        if (!requiredOverlays.isEmpty() && formatVersion < OverlayRequirement.SINCE_FORMAT) {
            throw new InvalidBundleException("a bundle of formatVersion " + formatVersion + " cannot declare required overlays"
                    + " (introduced by formatVersion " + OverlayRequirement.SINCE_FORMAT + ")");
        }
        if (requiredOverlays.size() > OverlayRequirement.MAX_PER_BUNDLE) {
            throw new InvalidBundleException("a bundle requires at most " + OverlayRequirement.MAX_PER_BUNDLE + " overlays");
        }
        Set<String> overlayIds = new HashSet<>();
        for (OverlayRequirement required : requiredOverlays) {
            if (!overlayIds.add(required.id())) {
                throw new InvalidBundleException("overlay required twice: " + required.id());
            }
        }
        Set<String> seen = new HashSet<>();
        long total = 0;
        for (BundleEntry entry : entries) {
            if (entry.type().sinceFormatVersion() > formatVersion) {
                throw new InvalidBundleException("a bundle of formatVersion " + formatVersion + " cannot contain " + entry.type()
                        + " artifacts (introduced by formatVersion " + entry.type().sinceFormatVersion() + ")");
            }
            if (!seen.add(entry.type() + "/" + entry.key())) {
                throw new InvalidBundleException("duplicate artifact: " + entry.type() + " " + entry.key());
            }
            int size = entry.content().length;
            if (size > MAX_ENTRY_BYTES) {
                throw new InvalidBundleException("artifact " + entry.type() + " " + entry.key() + " exceeds "
                        + MAX_ENTRY_BYTES + " bytes");
            }
            total += size;
        }
        if (total > MAX_TOTAL_BYTES) {
            throw new InvalidBundleException("bundle exceeds " + MAX_TOTAL_BYTES + " bytes");
        }
    }

    /** Refuse un format que cette instance ne sait pas lire. */
    public static void requireReadable(int formatVersion) {
        if (formatVersion < MIN_FORMAT_VERSION || formatVersion > MAX_FORMAT_VERSION) {
            throw new InvalidBundleException("unsupported bundle formatVersion " + formatVersion + " (this instance reads "
                    + MIN_FORMAT_VERSION + " to " + MAX_FORMAT_VERSION + ")");
        }
    }

    /** Somme de contrôle du contenu logique (types, clés, octets) : identifie le bundle indépendamment de son archivage. */
    public String sha256() {
        StringBuilder canonical = new StringBuilder();
        entries.stream()
                .sorted(java.util.Comparator.comparing((BundleEntry e) -> e.type().ordinal()).thenComparing(BundleEntry::key))
                .forEach(e -> canonical.append(e.type()).append('/').append(e.key()).append(':').append(e.sha256()).append('\n'));
        // Les exigences font partie de l'empreinte (la garde du plan à l'application les couvre) ; sans exigence, l'empreinte d'un
        // bundle déjà journalisé ne change pas.
        requiredOverlays.stream().sorted(java.util.Comparator.comparing(OverlayRequirement::id))
                .forEach(r -> canonical.append("requires-overlay/").append(r.id()).append(':').append(r.range()).append('\n'));
        return BundleEntry.sha256(canonical.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public java.util.Optional<BundleEntry> find(ArtifactType type, String key) {
        return entries.stream().filter(e -> e.type() == type && e.key().equals(key)).findFirst();
    }

    public List<BundleEntry> of(ArtifactType type) {
        return entries.stream().filter(e -> e.type() == type).sorted(java.util.Comparator.comparing(BundleEntry::key)).toList();
    }
}

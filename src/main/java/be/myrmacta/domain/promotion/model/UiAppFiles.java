package be.myrmacta.domain.promotion.model;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Interface applicative d'un bundle (arborescence {@code ui/}) : chemins relatifs sûrs et bornes. Les bornes reprennent celles du
 * validateur de l'interface (fichiers, taille d'un fichier, total) pour qu'un bundle accepté ici ne soit jamais refusé pour sa seule
 * taille plus loin.
 */
public final class UiAppFiles {

    public static final int MAX_FILES = 2000;
    public static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    /** Plus strict que le validateur (16 Mio) : octets UTF-8 des fichiers, avant tout échappement. */
    public static final int MAX_TOTAL_BYTES = 8 * 1024 * 1024;
    /**
     * Taille du document JSON canonique une fois les fichiers échappés (guillemet, antislash et saut de ligne : 2 octets ; autre caractère
     * de contrôle : 6) : sous {@link ConfigurationBundle#MAX_ENTRY_BYTES}, avec une marge d'un Mio pour la structure. Contrôlée avant de
     * construire le document, jamais après.
     */
    public static final long MAX_ESCAPED_BYTES = ConfigurationBundle.MAX_ENTRY_BYTES - 1024L * 1024L;
    public static final int MAX_PATH_CHARS = 200;
    public static final int MAX_DEPTH = 8;
    /**
     * Interfaces par instance, et plafond de leur taille cumulée en octets de document JSON : sous {@link ConfigurationBundle#MAX_TOTAL_BYTES}
     * avec dix Mio de marge pour les autres artefacts, afin que l'export de l'instance reste possible.
     */
    public static final int MAX_APPS = 20;
    public static final long MAX_INSTANCE_BYTES = ConfigurationBundle.MAX_TOTAL_BYTES - 10L * 1024 * 1024;

    /** Identifiant d'interface : kebab-case, 64 caractères au plus ; il devient un segment d'URL et de clé de stockage. */
    private static final Pattern APP_ID = Pattern.compile("[a-z][a-z0-9-]{0,63}");
    /**
     * La ligne {@code id:} de premier niveau de {@code app.yaml} (guillemets et commentaire de fin de ligne admis) ; seul {@code \n}
     * termine une ligne, comme dans l'expression SQL de la migration 060.
     */
    private static final Pattern ID_LINE = Pattern.compile(
            "^id:[ \\t]+[\"']?([a-z][a-z0-9-]{0,63})[\"']?[ \\t]*(?:#[^\\n]*)?\\r?$", Pattern.MULTILINE | Pattern.UNIX_LINES);
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]*");

    private UiAppFiles() {}

    public static boolean isValidId(String id) {
        return id != null && APP_ID.matcher(id).matches();
    }

    /** L'identifiant déclaré par {@code app.yaml} de l'interface, s'il est lisible et de forme valide. */
    public static java.util.Optional<String> declaredId(Map<String, String> files) {
        String manifest = files.get("app.yaml");
        if (manifest == null) {
            return java.util.Optional.empty();
        }
        java.util.regex.Matcher m = ID_LINE.matcher(manifest);
        if (!m.find()) {
            return java.util.Optional.empty();
        }
        String id = m.group(1);
        return m.find() ? java.util.Optional.empty() : java.util.Optional.of(id); // deux lignes id: : ambigu, refusé
    }

    /** Octets du document JSON d'un ensemble de fichiers (même mesure que le stockage), sans construire le document. */
    public static long encodedBytes(Map<String, String> files) {
        long bytes = 16;
        for (Map.Entry<String, String> file : files.entrySet()) {
            bytes += escapedBytes(file.getKey()) + 6L + escapedBytes(file.getValue());
        }
        return bytes;
    }

    /** Un chemin relatif à {@code ui/} : segments simples séparés par {@code /}, jamais absolu, jamais {@code ..}. */
    public static void requireSafePath(String path) {
        if (path == null || path.isEmpty() || path.length() > MAX_PATH_CHARS) {
            throw new InvalidBundleException("invalid interface file path (empty or longer than " + MAX_PATH_CHARS + " characters)");
        }
        String[] segments = path.split("/", -1);
        if (segments.length > MAX_DEPTH) {
            throw new InvalidBundleException("interface file path deeper than " + MAX_DEPTH + " levels");
        }
        for (String segment : segments) {
            if (!SEGMENT.matcher(segment).matches()) {
                throw new InvalidBundleException("invalid interface file path");
            }
        }
    }

    /** Contrôle l'ensemble : chemins, nombre, taille de chaque fichier et total, en octets UTF-8. */
    public static void requireWithinBounds(Map<String, String> files) {
        if (files.isEmpty()) {
            throw new InvalidBundleException("an interface holds at least one file");
        }
        if (files.size() > MAX_FILES) {
            throw new InvalidBundleException("an interface holds at most " + MAX_FILES + " files");
        }
        long total = 0;
        long escaped = 0;
        for (Map.Entry<String, String> file : files.entrySet()) {
            requireSafePath(file.getKey());
            if (file.getValue() == null) {
                throw new InvalidBundleException("an interface file has no content");
            }
            int bytes = file.getValue().getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_FILE_BYTES) {
                throw new InvalidBundleException("an interface file exceeds " + MAX_FILE_BYTES + " bytes");
            }
            total += bytes;
            escaped += file.getKey().length() + 6L + escapedBytes(file.getValue());
        }
        if (total > MAX_TOTAL_BYTES) {
            throw new InvalidBundleException("the interface exceeds " + MAX_TOTAL_BYTES + " bytes");
        }
        if (escaped > MAX_ESCAPED_BYTES) {
            throw new InvalidBundleException("the interface exceeds " + MAX_ESCAPED_BYTES + " bytes once escaped in JSON");
        }
        requireNoCollision(files.keySet());
    }

    /** Octets que prend un texte dans un document JSON UTF-8 (hors guillemets autour). */
    private static long escapedBytes(String text) {
        long size = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\' || c == '\n' || c == '\r' || c == '\t' || c == '\b' || c == '\f') {
                size += 2;
            } else if (c < 0x20) {
                size += 6;
            } else if (c < 0x80) {
                size += 1;
            } else if (c < 0x800) {
                size += 2;
            } else {
                size += 3; // un substitut compte 3 + 3 pour ses deux unités : majorant sûr de 4 octets
            }
        }
        return size;
    }

    /** Deux chemins égaux à la casse près, ou un fichier qui est aussi un dossier, se marcheraient dessus à l'extraction. */
    private static void requireNoCollision(java.util.Set<String> paths) {
        java.util.Set<String> lower = new java.util.HashSet<>();
        for (String path : paths) {
            if (!lower.add(path.toLowerCase(java.util.Locale.ROOT))) {
                throw new InvalidBundleException("interface file paths collide (same name up to case)");
            }
        }
        for (String path : lower) {
            for (int slash = path.indexOf('/'); slash != -1; slash = path.indexOf('/', slash + 1)) {
                if (lower.contains(path.substring(0, slash))) {
                    throw new InvalidBundleException("interface file paths collide (a file is also a folder)");
                }
            }
        }
    }

    /**
     * Empreinte de l'interface : SHA-256 des lignes {@code chemin + espace + SHA-256 du fichier + saut de ligne}, triées par chemin.
     * Ne dépend que des chemins et des octets des fichiers, pas de leur encodage JSON : elle se recalcule hors de Java.
     */
    public static String fingerprint(Map<String, String> files) {
        StringBuilder lines = new StringBuilder();
        new java.util.TreeMap<>(files).forEach((path, text) -> lines.append(path).append(' ')
                .append(BundleEntry.sha256(text.getBytes(StandardCharsets.UTF_8))).append('\n'));
        return BundleEntry.sha256(lines.toString().getBytes(StandardCharsets.UTF_8));
    }
}

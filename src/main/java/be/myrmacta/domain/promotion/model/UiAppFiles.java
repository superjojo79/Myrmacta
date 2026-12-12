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
    /** Plus strict que le validateur (16 Mio) : le document JSON de l'artefact reste sous {@link ConfigurationBundle#MAX_ENTRY_BYTES}. */
    public static final int MAX_TOTAL_BYTES = 8 * 1024 * 1024;
    public static final int MAX_PATH_CHARS = 200;
    public static final int MAX_DEPTH = 8;

    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]*");

    private UiAppFiles() {}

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
        }
        if (total > MAX_TOTAL_BYTES) {
            throw new InvalidBundleException("the interface exceeds " + MAX_TOTAL_BYTES + " bytes");
        }
    }
}

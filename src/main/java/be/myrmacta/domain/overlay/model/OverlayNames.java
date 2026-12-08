package be.myrmacta.domain.overlay.model;

/**
 * TODO §163 (D-OVERLAY-HOST-API) — règle des noms de dépôt d'un overlay : relatifs, séparés par {@code /}, sans segment
 * vide, {@code .} ni {@code ..}, sans {@code \}, {@code :} ni NUL. Un nom refusé n'atteint jamais l'espace de travail.
 */
public final class OverlayNames {

    /** Longueur maximale d'un nom de dépôt, en caractères. */
    public static final int MAX_LENGTH = 200;

    private OverlayNames() {}

    public static boolean isSafeDepositName(String name) {
        if (name == null || name.isEmpty() || name.length() > MAX_LENGTH) {
            return false;
        }
        if (name.indexOf('\\') >= 0 || name.indexOf(':') >= 0 || name.indexOf('\0') >= 0) {
            return false;
        }
        for (String segment : name.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                return false;
            }
        }
        return true;
    }
}

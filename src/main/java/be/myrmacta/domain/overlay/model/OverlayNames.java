package be.myrmacta.domain.overlay.model;

/**
 * TODO §163 (D-OVERLAY-HOST-API) — règle des noms de dépôt d'un overlay : relatifs, séparés par {@code /}, sans segment
 * vide, {@code .} ni {@code ..}, sans {@code \} ni {@code :}, sans caractère de contrôle, de format (bidirectionnel, largeur
 * nulle) ni séparateur de ligne ou de paragraphe, aucun segment terminé par un point ou une espace (ignorés par Windows), des
 * segments de 100 caractères au plus. Un nom refusé n'atteint jamais l'espace de travail. Deux noms qui ne diffèrent que par la
 * casse ou la normalisation Unicode sont le même dépôt ({@link #collisionKey}).
 */
public final class OverlayNames {

    /** Longueur maximale d'un nom de dépôt, en caractères. */
    public static final int MAX_LENGTH = 200;

    /** Longueur maximale d'un segment, en caractères. */
    public static final int MAX_SEGMENT_LENGTH = 100;

    private OverlayNames() {}

    /** Clé de détection des doublons : normalisation NFC puis minuscules, pour qu'un système insensible à la casse n'écrase rien. */
    public static String collisionKey(String name) {
        return java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFC).toLowerCase(java.util.Locale.ROOT);
    }

    public static boolean isSafeDepositName(String name) {
        if (name == null || name.isEmpty() || name.length() > MAX_LENGTH) {
            return false;
        }
        if (name.indexOf('\\') >= 0 || name.indexOf(':') >= 0) {
            return false;
        }
        for (int i = 0; i < name.length(); ) {
            int c = name.codePointAt(i);
            int type = Character.getType(c);
            if (Character.isISOControl(c)
                    || type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR
                    || type == Character.UNASSIGNED
                    || type == Character.SURROGATE
                    || type == Character.PRIVATE_USE) {
                return false;
            }
            i += Character.charCount(c);
        }
        for (String segment : name.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..") || segment.length() > MAX_SEGMENT_LENGTH
                    || segment.endsWith(".") || segment.endsWith(" ")) {
                return false;
            }
        }
        return true;
    }
}

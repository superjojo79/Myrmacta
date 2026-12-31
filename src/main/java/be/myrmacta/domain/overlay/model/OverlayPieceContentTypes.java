package be.myrmacta.domain.overlay.model;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * TODO §200 (D-OVERLAY-PIECES) — type de contenu d'une pièce déposée, déduit de l'extension de son nom (l'API hôte v1
 * ne porte pas de type MIME). Seules les extensions connues sont reprises ; le contenu est ensuite contrôlé par
 * {@code AttachmentContentSniffer} et le port antivirus, et le type doit être autorisé par l'instance.
 */
public final class OverlayPieceContentTypes {

    private static final Map<String, String> BY_EXTENSION = Map.of(
            "pdf", "application/pdf",
            "png", "image/png",
            "jpg", "image/jpeg",
            "jpeg", "image/jpeg",
            "docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "txt", "text/plain",
            "json", "application/json");

    private OverlayPieceContentTypes() {}

    /** Type MIME correspondant à l'extension du dépôt, vide si l'extension est absente ou inconnue. */
    public static Optional<String> ofDepositName(String depositName) {
        if (depositName == null) {
            return Optional.empty();
        }
        String base = filenameOf(depositName);
        int dot = base.lastIndexOf('.');
        if (dot < 0 || dot == base.length() - 1) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_EXTENSION.get(base.substring(dot + 1).toLowerCase(Locale.ROOT)));
    }

    /** Dernier segment d'un nom de dépôt relatif (jamais vide pour un nom sûr). */
    public static String filenameOf(String depositName) {
        int slash = depositName.lastIndexOf('/');
        return slash < 0 ? depositName : depositName.substring(slash + 1);
    }
}

package be.myrmacta.domain.overlay.model;

/**
 * TODO §200 (D-OVERLAY-PIECES) — une pièce déposée est refusée par l'hôte (dépôt vide, extension/type non repris,
 * contenu qui ne correspond pas au type déclaré, antivirus). Message fixe par code : ni nom ni contenu de pièce.
 */
public final class OverlayPieceRefusedException extends RuntimeException {

    /** Motif du refus, sans donnée de la pièce. */
    public enum Code {
        EMPTY,
        UNSUPPORTED_TYPE,
        CONTENT_MISMATCH,
        SCAN_REJECTED
    }

    private final Code code;

    public OverlayPieceRefusedException(Code code) {
        super("overlay piece refused: " + code);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}

package be.myrmacta.domain.signature.model;

/**
 * Une page du document, ou une image qu'il faudrait décoder pour la vérifier, dépasse le plafond de pixels
 * (TODO §164, D-EID-ZONE-BUDGET). La préparation et l'assemblage échouent avant le condensé : un repli invisible
 * serait refusé ensuite de la même façon, après la saisie du code PIN.
 */
public final class SignaturePageTooLargeException extends RuntimeException {

    public static final String CODE = "SIGNATURE_PAGE_TOO_LARGE";

    public SignaturePageTooLargeException() {
        super("document page or image exceeds the pixel budget");
    }

    /** Code du problème HTTP si {@code failure} est ce refus, sinon {@code null}. */
    public static String codeOf(Throwable failure) {
        if (failure instanceof SignaturePageTooLargeException) {
            return CODE;
        }
        return null;
    }
}

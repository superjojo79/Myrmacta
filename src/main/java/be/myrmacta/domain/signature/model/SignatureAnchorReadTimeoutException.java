package be.myrmacta.domain.signature.model;

/**
 * La lecture du repère de signature a dépassé son délai (TODO §164, D-EID-ANCHOR-TIMEOUT). Préparation et
 * assemblage échouent de la même façon : un repli vers une signature invisible changerait les octets signés.
 */
public final class SignatureAnchorReadTimeoutException extends RuntimeException {

    public static final String CODE = "SIGNATURE_ANCHOR_READ_TIMEOUT";

    public SignatureAnchorReadTimeoutException(Throwable cause) {
        super("signature anchor read exceeded its time budget", cause);
    }

    /** Code du problème HTTP si {@code failure} est ce délai, sinon {@code null}. */
    public static String codeOf(Throwable failure) {
        if (failure instanceof SignatureAnchorReadTimeoutException) {
            return CODE;
        }
        return null;
    }
}

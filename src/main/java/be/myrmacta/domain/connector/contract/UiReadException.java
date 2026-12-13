package be.myrmacta.domain.connector.contract;

/**
 * Refus d'une lecture exposée à l'interface applicative. Le message est fixe par motif : il ne recopie ni valeur d'entrée ni
 * contenu de la réponse du service.
 */
public final class UiReadException extends RuntimeException {

    /** Motif du refus, dans l'ordre où il est constaté. */
    public enum Reason {
        /** Rien n'est exposé sous ce nom (instance, opération, méthode ou schéma de réponse). */
        NOT_EXPOSED("this read is not exposed"),
        /** L'utilisateur n'est dans aucun groupe autorisé. */
        FORBIDDEN("this read is not allowed for the user"),
        /** Entrée hors du contrat. */
        INVALID_INPUT("the read input is not valid"),
        /** Le service n'a pas répondu normalement. */
        UNAVAILABLE("the service did not answer the read"),
        /** Réponse trop grande ou trop complexe pour être réduite. */
        TOO_LARGE("the service answer is too large");

        private final String message;

        Reason(String message) {
            this.message = message;
        }

        String message() {
            return message;
        }
    }

    private final Reason reason;

    public UiReadException(Reason reason) {
        super(reason.message());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}

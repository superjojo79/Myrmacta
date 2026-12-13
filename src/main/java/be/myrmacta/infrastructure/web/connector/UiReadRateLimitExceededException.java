package be.myrmacta.infrastructure.web.connector;

/** Plafond d'appels de lecture dépassé pour un utilisateur ; le message ne nomme personne. */
public class UiReadRateLimitExceededException extends RuntimeException {

    public UiReadRateLimitExceededException() {
        super("Too many reads: retry later");
    }
}

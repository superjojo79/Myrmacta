package be.myrmacta.domain.connector.port.out;

/** La réponse ou son schéma dépasse les bornes de la réduction (profondeur, nombre de nœuds). Ne recopie aucune valeur. */
public final class ResponseTooComplexException extends IllegalArgumentException {

    public ResponseTooComplexException(String message) {
        super(message);
    }
}

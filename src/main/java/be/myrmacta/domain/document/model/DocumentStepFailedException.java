package be.myrmacta.domain.document.model;

/**
 * Registre §191 — une étape de processus « document » n'a pas produit son PDF : la complétion ou le démarrage est refusé.
 * Le message nomme le modèle et, quand on le connaît, la variable en cause ; jamais une valeur du dossier.
 */
public class DocumentStepFailedException extends RuntimeException {

    public DocumentStepFailedException(String message, Throwable cause) {
        super(message, cause);
    }

    public DocumentStepFailedException(String message) {
        super(message);
    }
}

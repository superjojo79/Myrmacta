package be.myrmacta.domain.connector.model;

/**
 * TODO §175 (D-EBOX-PURGE) — la ligne de dossier n'a pas pu être écrite et le fichier déjà stocké n'a pas pu être effacé. La
 * référence est rendue au connecteur, qui peut annuler sa remise pour que l'effacement soit repris.
 */
public final class UnerasedAttachmentException extends RuntimeException {

    private final String storageRef;

    public UnerasedAttachmentException(String storageRef, RuntimeException cause) {
        super("a stored attachment could not be erased", cause);
        this.storageRef = storageRef;
    }

    public String storageRef() {
        return storageRef;
    }
}

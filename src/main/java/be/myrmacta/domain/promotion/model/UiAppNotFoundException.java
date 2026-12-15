package be.myrmacta.domain.promotion.model;

/** Aucune interface de cet identifiant (réglage d'accès d'une interface absente). */
public final class UiAppNotFoundException extends RuntimeException {

    public UiAppNotFoundException(String appId) {
        super("ui app not found: " + appId);
    }
}

package be.myrmacta.domain.promotion.model;

/** Trop de lectures d'interfaces en cours : l'appel est refusé pour ne pas bloquer les threads de requête (à réessayer). */
public final class UiAppBusyException extends RuntimeException {

    public UiAppBusyException() {
        super("ui app loads busy", null, false, false);
    }
}

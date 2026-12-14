package be.myrmacta.infrastructure.web.connector;

/** Corps d'une demande de lecture au-delà de {@link UiReadController#MAX_BODY_BYTES}. */
public class UiReadBodyTooLargeException extends RuntimeException {

    public UiReadBodyTooLargeException() {
        super("The read request is too large");
    }
}

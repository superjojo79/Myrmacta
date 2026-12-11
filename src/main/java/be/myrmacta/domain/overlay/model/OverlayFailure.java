package be.myrmacta.domain.overlay.model;

/**
 * TODO §163 — échec d'un appel d'overlay. Le message est fixe par code : il ne recopie jamais ni entrée, ni sortie, ni
 * message de l'overlay (qui peut contenir des données du dossier).
 */
public final class OverlayFailure extends RuntimeException {

    /** Cause de l'échec. */
    public enum Code {
        NOT_LOADED("overlay not loaded"),
        BUSY("too many overlay calls in progress"),
        INPUT_TOO_LARGE("overlay input exceeds the limit"),
        TIMEOUT("overlay call exceeded its time limit"),
        MEMORY("overlay call exceeded its memory limit"),
        TRAP("overlay call aborted"),
        DEPOSIT_REFUSED("overlay deposit refused"),
        RESULT_INVALID("overlay result is missing or exceeds the limit");

        private final String message;

        Code(String message) {
            this.message = message;
        }
    }

    private final Code code;

    public OverlayFailure(Code code) {
        super(code.message);
        this.code = code;
    }

    public Code code() {
        return code;
    }
}

package be.myrmacta.domain.overlay.model;

/**
 * TODO §163 (D-OVERLAY-LIMITS) — plafonds d'un appel d'overlay. Le manifeste demande des plafonds, l'opérateur fixe un
 * plafond au-dessus duquel un overlay est refusé à l'installation ; {@link #HARD_MAXIMUM} est la limite que rien ne
 * relève. La mémoire est comptée en pages WebAssembly de 64 Kio.
 *
 * @param memoryPages     pages de 64 Kio que l'instance peut occuper au plus
 * @param timeoutMillis   durée maximale d'un appel avant interruption
 * @param maxInputBytes   taille maximale de l'entrée copiée dans l'instance
 * @param maxDeposits     nombre maximal de dépôts d'un appel
 * @param maxDepositBytes total maximal des dépôts d'un appel, en octets
 * @param maxResultBytes  taille maximale du résultat renvoyé, en octets
 */
public record OverlayLimits(
        int memoryPages, long timeoutMillis, int maxInputBytes, int maxDeposits, long maxDepositBytes, int maxResultBytes) {

    /** 512 Mio, deux minutes, 128 Mio, 1 000 dépôts, 256 Mio, 1 Mio de résultat. */
    public static final OverlayLimits HARD_MAXIMUM =
            new OverlayLimits(8_192, 120_000L, 128 * 1024 * 1024, 1_000, 256L * 1024 * 1024, 1024 * 1024);

    /** 64 Mio, dix secondes, 16 Mio, 200 dépôts, 64 Mio, 64 Kio de résultat. */
    public static final OverlayLimits DEFAULTS =
            new OverlayLimits(1_024, 10_000L, 16 * 1024 * 1024, 200, 64L * 1024 * 1024, 64 * 1024);

    public OverlayLimits {
        require(memoryPages, 1, 8_192, "memoryPages");
        require(timeoutMillis, MIN_TIMEOUT_MILLIS, 120_000L, "timeoutMillis");
        require(maxInputBytes, 1, 128 * 1024 * 1024, "maxInputBytes");
        require(maxDeposits, 1, 1_000, "maxDeposits");
        require(maxDepositBytes, 1, 256L * 1024 * 1024, "maxDepositBytes");
        require(maxResultBytes, 1, 1024 * 1024, "maxResultBytes");
    }

    /**
     * Plancher du délai : en dessous, un appel peut expirer avant même que son fil ait démarré (démarrage à froid d'un
     * module), ce qui rend l'overlay inutilisable ; il n'apporte aucune protection en échange.
     */
    public static final long MIN_TIMEOUT_MILLIS = 50L;

    private static void require(long value, long min, long max, String name) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max);
        }
    }

    /** Vrai si chaque plafond est au plus égal à celui de {@code ceiling}. */
    public boolean isWithin(OverlayLimits ceiling) {
        return memoryPages <= ceiling.memoryPages
                && timeoutMillis <= ceiling.timeoutMillis
                && maxInputBytes <= ceiling.maxInputBytes
                && maxDeposits <= ceiling.maxDeposits
                && maxDepositBytes <= ceiling.maxDepositBytes
                && maxResultBytes <= ceiling.maxResultBytes;
    }
}

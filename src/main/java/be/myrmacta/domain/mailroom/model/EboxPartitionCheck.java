package be.myrmacta.domain.mailroom.model;

/**
 * TODO §164 (D-EBOX-PARTITION-NOTICE) — dernier contrôle des partitions d'une instance {@code ebox-inbound}, visible par
 * l'administrateur du tenant. {@code MISSING} : partitions configurées absentes de l'eBox ({@code detail} = leurs identifiants).
 * {@code FORBIDDEN} : l'API Partition a répondu 403 ({@code detail} vide).
 */
public record EboxPartitionCheck(String code, String detail) {

    public static final String MISSING = "MISSING";
    public static final String FORBIDDEN = "FORBIDDEN";

    public EboxPartitionCheck {
        if (detail == null) {
            throw new IllegalArgumentException("detail is required");
        }
    }
}

package be.myrmacta.domain.connector.port.out;

import java.util.UUID;

/** Trace d'administration des lectures exposées à l'interface applicative. */
public interface UiReadsAudit {

    /** Une révision de contrat vient d'être activée et redéfinit une opération exposée (autre chemin, méthode ou schémas). */
    void exposedReadRedefined(UUID instanceId, String operationId, String actorId);
}

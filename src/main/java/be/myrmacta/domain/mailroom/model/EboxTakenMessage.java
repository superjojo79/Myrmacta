package be.myrmacta.domain.mailroom.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * TODO §150 (D-EBOX-JOURNAL) et §165 (D-EBOX-DOSSIER) — message eBox pris en charge : l'eBox lue (numéro BCE), le registre qui
 * l'a servi, son identifiant, la partition lue, l'instance de connecteur qui l'a remis, et le dossier de courrier créé pour lui.
 * {@code dossierId} est nul pour une ligne inscrite avant ce lien.
 */
public record EboxTakenMessage(
        String tenantId,
        String enterpriseNumber,
        String registryId,
        String messageId,
        String partition,
        UUID connectorInstanceId,
        Instant takenAt,
        UUID dossierId) {

    public EboxTakenMessage {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(enterpriseNumber, "enterpriseNumber");
        Objects.requireNonNull(registryId, "registryId");
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(partition, "partition");
        Objects.requireNonNull(connectorInstanceId, "connectorInstanceId");
        Objects.requireNonNull(takenAt, "takenAt");
    }
}

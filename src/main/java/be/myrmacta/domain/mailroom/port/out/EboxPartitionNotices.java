package be.myrmacta.domain.mailroom.port.out;

import be.myrmacta.domain.mailroom.model.EboxPartitionCheck;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * TODO §164 (D-EBOX-PARTITION-NOTICE) — état du contrôle de partitions d'une instance {@code ebox-inbound}, une ligne par
 * instance. L'administrateur du tenant le lit avec le connecteur ; il remplace le warn répété du journal serveur.
 */
public interface EboxPartitionNotices {

    void save(UUID connectorInstanceId, EboxPartitionCheck check);

    void clear(UUID connectorInstanceId);

    Optional<EboxPartitionCheck> find(UUID connectorInstanceId);

    /** Les contrôles des instances demandées ; une collection vide ne touche pas la base. */
    Map<UUID, EboxPartitionCheck> findByInstanceIds(Collection<UUID> connectorInstanceIds);
}

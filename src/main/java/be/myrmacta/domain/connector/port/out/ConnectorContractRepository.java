package be.myrmacta.domain.connector.port.out;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ContractDraft;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Stockage des révisions de contrat d'une instance (TODO §158). Les révisions sont immuables, une seule est active. */
public interface ConnectorContractRepository {

    Optional<ConnectorContract> findActive(String tenantId, UUID instanceId);

    Optional<ConnectorContract> findRevision(String tenantId, UUID instanceId, int revision);

    /** Révisions de la plus récente à la plus ancienne. */
    List<ConnectorContract> history(String tenantId, UUID instanceId);

    /** Ajoute la révision suivante, la rend active et désactive la précédente, dans une même transaction. */
    ConnectorContract appendRevision(
            String tenantId, UUID instanceId, ContractDraft content, String sha256, Instant at, String createdBy);
}

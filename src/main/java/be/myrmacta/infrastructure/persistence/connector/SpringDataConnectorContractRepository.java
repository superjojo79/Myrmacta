package be.myrmacta.infrastructure.persistence.connector;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface SpringDataConnectorContractRepository extends JpaRepository<ConnectorContractJpaEntity, UUID> {

    Optional<ConnectorContractJpaEntity> findByTenantIdAndInstanceIdAndActiveTrue(String tenantId, UUID instanceId);

    Optional<ConnectorContractJpaEntity> findByTenantIdAndInstanceIdAndRevision(
            String tenantId, UUID instanceId, int revision);

    List<ConnectorContractJpaEntity> findByTenantIdAndInstanceIdOrderByRevisionDesc(String tenantId, UUID instanceId);
}

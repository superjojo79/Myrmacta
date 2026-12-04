package be.myrmacta.infrastructure.persistence.connector;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.port.out.ConnectorContractRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** TODO §158 : révisions de contrat en JPA ; le contenu est sérialisé en JSON, jamais interprété par la base. */
@Component
class JpaConnectorContractRepositoryAdapter implements ConnectorContractRepository {

    private final SpringDataConnectorContractRepository repository;
    private final ObjectMapper mapper;

    JpaConnectorContractRepositoryAdapter(SpringDataConnectorContractRepository repository, ObjectMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ConnectorContract> findActive(String tenantId, UUID instanceId) {
        return repository.findByTenantIdAndInstanceIdAndActiveTrue(tenantId, instanceId).map(this::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ConnectorContract> findRevision(String tenantId, UUID instanceId, int revision) {
        return repository.findByTenantIdAndInstanceIdAndRevision(tenantId, instanceId, revision).map(this::toDomain);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ConnectorContract> history(String tenantId, UUID instanceId) {
        return repository.findByTenantIdAndInstanceIdOrderByRevisionDesc(tenantId, instanceId).stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    @Transactional
    public ConnectorContract appendRevision(
            String tenantId, UUID instanceId, ContractDraft content, String sha256, Instant at, String createdBy) {
        try {
            return append(tenantId, instanceId, content, sha256, at, createdBy);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // Deux écritures simultanées : les contraintes d'unicité départagent, la perdante recommence.
            throw new be.myrmacta.domain.connector.model.ConnectorValidationException(
                    "contract: concurrent update, retry");
        }
    }

    private ConnectorContract append(
            String tenantId, UUID instanceId, ContractDraft content, String sha256, Instant at, String createdBy) {
        List<ConnectorContractJpaEntity> existing =
                repository.findByTenantIdAndInstanceIdOrderByRevisionDesc(tenantId, instanceId);
        int next = existing.isEmpty() ? 1 : existing.get(0).revision() + 1;
        existing.stream().filter(ConnectorContractJpaEntity::active).forEach(entity -> {
            entity.deactivate();
            repository.saveAndFlush(entity);
        });
        ConnectorContractJpaEntity saved = repository.saveAndFlush(new ConnectorContractJpaEntity(
                UUID.randomUUID(),
                tenantId,
                instanceId,
                next,
                true,
                write(content),
                sha256,
                content.operations().size(),
                at,
                createdBy));
        return toDomain(saved);
    }

    private String write(ContractDraft content) {
        try {
            return mapper.writeValueAsString(Map.of("schemas", content.schemas(), "operations", content.operations()));
        } catch (JacksonException e) {
            throw new IllegalStateException("Cannot serialize a connector contract", e);
        }
    }

    private ConnectorContract toDomain(ConnectorContractJpaEntity entity) {
        try {
            Stored stored = mapper.readValue(entity.content(), new TypeReference<Stored>() {});
            return new ConnectorContract(
                    entity.instanceId(),
                    entity.tenantId(),
                    entity.revision(),
                    entity.active(),
                    new ContractDraft(stored.schemas(), stored.operations()),
                    entity.sha256(),
                    entity.createdAt(),
                    entity.createdBy());
        } catch (JacksonException e) {
            throw new IllegalStateException("Cannot read a stored connector contract", e);
        }
    }

    private record Stored(Map<String, Map<String, Object>> schemas, List<ConnectorOperation> operations) {}
}

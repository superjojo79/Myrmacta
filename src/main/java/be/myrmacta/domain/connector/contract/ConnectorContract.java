package be.myrmacta.domain.connector.contract;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Une révision immuable du contrat d'une instance. Une seule est active à la fois. */
public record ConnectorContract(
        UUID instanceId,
        String tenantId,
        int revision,
        boolean active,
        ContractDraft content,
        String sha256,
        Instant createdAt,
        String createdBy) {

    public ConnectorContract {
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(sha256, "sha256");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    public Map<String, Map<String, Object>> schemas() {
        return content.schemas();
    }

    public List<ConnectorOperation> operations() {
        return content.operations();
    }

    public Optional<ConnectorOperation> operation(String operationId) {
        return content.operations().stream().filter(op -> op.operationId().equals(operationId)).findFirst();
    }
}

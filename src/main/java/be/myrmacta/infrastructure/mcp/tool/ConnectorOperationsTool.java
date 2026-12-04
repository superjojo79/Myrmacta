package be.myrmacta.infrastructure.mcp.tool;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.SchemaSkeleton;
import be.myrmacta.domain.connector.port.in.ManageConnectorContractUseCase;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.mcp.McpAccessContextFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * Lecture du contrat d'une instance {@code http-rest} pour aider à écrire un « Appeler un connecteur »
 * (TODO §158, D-CONTRACT-DESIGN-AID). Lecture seule : rien n'est écrit, aucun appel n'est fait au service.
 */
@Component
public class ConnectorOperationsTool {

    private final ManageConnectorContractUseCase contracts;
    private final TenantProperties tenantProperties;
    private final McpAccessContextFactory accessContextFactory;

    public ConnectorOperationsTool(
            ManageConnectorContractUseCase contracts,
            TenantProperties tenantProperties,
            McpAccessContextFactory accessContextFactory) {
        this.contracts = Objects.requireNonNull(contracts, "contracts");
        this.tenantProperties = Objects.requireNonNull(tenantProperties, "tenantProperties");
        this.accessContextFactory = Objects.requireNonNull(accessContextFactory, "accessContextFactory");
    }

    @McpTool(
            name = "list_connector_operations",
            description = "List the operations of the active contract of an http-rest connector instance "
                    + "(operationId, method, path, summary). Use the operationId in flowable:connectorOperation.")
    public Map<String, Object> listConnectorOperations(
            @McpToolParam(required = true, description = "Connector instance id (UUID)") String instanceId) {
        ConnectorContract contract = active(instanceId);
        List<Map<String, Object>> operations = contract.operations().stream()
                .map(op -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("operationId", op.operationId());
                    row.put("method", op.method());
                    row.put("pathTemplate", op.pathTemplate());
                    row.put("summary", op.summary());
                    return row;
                })
                .toList();
        return Map.of("revision", contract.revision(), "sha256", contract.sha256(), "operations", operations);
    }

    @McpTool(
            name = "describe_connector_operation",
            description = "Describe one operation of the active contract: its schemas and a skeleton of the "
                    + "connectorRequest to fill (pathParams, query, headers, body: required fields only).")
    public Map<String, Object> describeConnectorOperation(
            @McpToolParam(required = true, description = "Connector instance id (UUID)") String instanceId,
            @McpToolParam(required = true, description = "operationId, as listed by list_connector_operations") String operationId) {
        ConnectorContract contract = active(instanceId);
        ConnectorOperation op = contract.operations().stream()
                .filter(candidate -> candidate.operationId().equals(operationId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown operationId (see list_connector_operations)"));
        Map<String, Object> skeleton = new LinkedHashMap<>();
        putIfPresent(skeleton, "pathParams", op.pathParams(), contract);
        putIfPresent(skeleton, "query", op.query(), contract);
        putIfPresent(skeleton, "headers", op.headers(), contract);
        if (op.requestBody() != null) {
            skeleton.put("body", SchemaSkeleton.of(op.requestBody().schema(), contract.schemas()));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("revision", contract.revision());
        result.put("operation", op);
        result.put("schemas", contract.schemas());
        result.put("connectorRequestSkeleton", skeleton);
        return result;
    }

    private static void putIfPresent(
            Map<String, Object> skeleton, String key, Map<String, Object> schema, ConnectorContract contract) {
        if (schema != null) {
            skeleton.put(key, SchemaSkeleton.of(schema, contract.schemas()));
        }
    }

    private ConnectorContract active(String instanceId) {
        return contracts.get(UUID.fromString(instanceId), tenantProperties.id(), accessContextFactory.currentActor());
    }
}

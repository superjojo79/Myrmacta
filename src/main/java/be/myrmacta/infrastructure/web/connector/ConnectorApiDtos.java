package be.myrmacta.infrastructure.web.connector;

import io.swagger.v3.oas.annotations.media.Schema;
import be.myrmacta.domain.connector.model.ConfigField;
import be.myrmacta.domain.connector.model.ConnectorCapability;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.out.ConnectorCatalog;
import be.myrmacta.domain.connector.usecase.ManageConnectorInstanceUseCaseImpl;
import be.myrmacta.domain.mailroom.model.EboxPartitionCheck;
import be.myrmacta.infrastructure.connector.i18n.ConnectorCatalogLocalizer;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

record CreateConnectorRequest(
        String name, String connectorType, Boolean enabled, Map<String, Object> config) {}

record UpdateConnectorRequest(String name, Boolean enabled, Map<String, Object> config, Boolean restore) {}

record ExecuteConnectorRequest(
        String signalName,
        String processInstanceId,
        Map<String, Object> variables,
        String url,
        String method,
        Object body,
        Map<String, Object> headers,
        String to,
        String subject,
        String operation,
        String storageRef,
        String content,
        String contentType) {

    Map<String, Object> toInputParams() {
        Map<String, Object> params = new LinkedHashMap<>();
        if (signalName != null && !signalName.isBlank()) {
            params.put("signalName", signalName);
        }
        if (processInstanceId != null && !processInstanceId.isBlank()) {
            params.put("processInstanceId", processInstanceId);
        }
        if (variables != null) {
            params.put("variables", variables);
        }
        if (url != null && !url.isBlank()) {
            params.put("url", url);
        }
        if (method != null && !method.isBlank()) {
            params.put("method", method);
        }
        if (body != null) {
            params.put("body", body);
        }
        if (headers != null) {
            params.put("headers", headers);
        }
        if (to != null && !to.isBlank()) {
            params.put("to", to);
        }
        if (subject != null && !subject.isBlank()) {
            params.put("subject", subject);
        }
        if (operation != null && !operation.isBlank()) {
            params.put("operation", operation);
        }
        if (storageRef != null && !storageRef.isBlank()) {
            params.put("storageRef", storageRef);
        }
        if (content != null && !content.isBlank()) {
            params.put("content", content);
        }
        if (contentType != null && !contentType.isBlank()) {
            params.put("contentType", contentType);
        }
        return params;
    }
}

record ConnectorResponse(
        UUID id,
        String tenantId,
        String name,
        String connectorType,
        boolean enabled,
        Map<String, Object> config,
        Map<String, Boolean> secretConfigured,
        // TODO §166 (D-EBOX-PARTITION-NOTICE) — absent tant que le contrôle de partitions n'a rien à signaler.
        @JsonInclude(JsonInclude.Include.NON_NULL) PartitionCheckResponse partitionCheck) {

    static ConnectorResponse from(ConnectorInstanceData data, ConnectorCatalog catalog) {
        return from(data, catalog, null);
    }

    static ConnectorResponse from(ConnectorInstanceData data, ConnectorCatalog catalog, EboxPartitionCheck partitionCheck) {
        MaskedConfig masked = maskSecrets(data.connectorType(), data.config(), catalog);
        return new ConnectorResponse(
                data.id(),
                data.tenantId(),
                data.name(),
                data.connectorType(),
                data.enabled(),
                masked.config(),
                masked.secretConfigured(),
                PartitionCheckResponse.from(partitionCheck));
    }

    /** Code {@code MISSING} (detail = identifiants) ou {@code FORBIDDEN} (detail vide). */
    record PartitionCheckResponse(@Schema(allowableValues = {"MISSING", "FORBIDDEN"}) String code, String detail) {
        static PartitionCheckResponse from(EboxPartitionCheck check) {
            return check == null ? null : new PartitionCheckResponse(check.code(), check.detail());
        }
    }

    // Reuses ManageConnectorInstanceUseCaseImpl.isSecretKey (name heuristic) plus
    // ConnectorCatalog.isPasswordField (the connector type's declared schema) instead of a
    // private name-only duplicate — a field like authHeaderValue carries a real credential but
    // doesn't match any name pattern, so the name heuristic alone missed it (adversarial review
    // follow-up, extension-mcp-flux-metier).
    private static MaskedConfig maskSecrets(String connectorType, Map<String, Object> config, ConnectorCatalog catalog) {
        Map<String, Object> masked = new LinkedHashMap<>();
        Map<String, Boolean> secretConfigured = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : config.entrySet()) {
            boolean isSecret = ManageConnectorInstanceUseCaseImpl.isSecretKey(entry.getKey())
                    || catalog.isPasswordField(connectorType, entry.getKey());
            if (isSecret && entry.getValue() != null) {
                masked.put(entry.getKey(), ManageConnectorInstanceUseCaseImpl.SECRET_MASK);
                secretConfigured.put(entry.getKey(), true);
            } else {
                masked.put(entry.getKey(), entry.getValue());
            }
        }
        return new MaskedConfig(Map.copyOf(masked), Map.copyOf(secretConfigured));
    }

    private record MaskedConfig(Map<String, Object> config, Map<String, Boolean> secretConfigured) {}
}

record ConnectorDefinitionResponse(
        String type, String label, ConnectorCapability capability, List<ConfigField> configSchema) {

    static ConnectorDefinitionResponse from(ConnectorCatalogLocalizer.LocalizedDefinition localized) {
        return new ConnectorDefinitionResponse(
                localized.type(), localized.label(), localized.capability(), localized.configSchema());
    }
}

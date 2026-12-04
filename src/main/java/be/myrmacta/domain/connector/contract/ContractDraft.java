package be.myrmacta.domain.connector.contract;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Contenu proposé pour une nouvelle révision : schémas nommés (cibles de {@code "$ref": "#/schemas/Nom"}) et opérations.
 */
public record ContractDraft(Map<String, Map<String, Object>> schemas, List<ConnectorOperation> operations) {

    public ContractDraft {
        schemas = schemas == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(schemas));
        operations = operations == null ? List.of() : List.copyOf(operations);
    }
}

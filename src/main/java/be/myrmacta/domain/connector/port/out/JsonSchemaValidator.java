package be.myrmacta.domain.connector.port.out;

import be.myrmacta.domain.connector.contract.SchemaViolation;
import java.util.List;
import java.util.Map;

/**
 * Validation d'une valeur contre un schéma du contrat (TODO §158). {@code cacheKey} identifie le schéma compilé (empreinte de la
 * révision et partie de l'opération) ; le résultat compte 20 écarts au plus et ne contient jamais la valeur.
 */
public interface JsonSchemaValidator {

    int MAX_VIOLATIONS = 20;

    List<SchemaViolation> validate(
            String cacheKey, Map<String, Map<String, Object>> named, Map<String, Object> schema, Object value);

    /** Comme {@link #validate} sur un corps texte : un texte qui n'est pas du JSON est un écart. */
    List<SchemaViolation> validateJsonText(
            String cacheKey, Map<String, Map<String, Object>> named, Map<String, Object> schema, String json);
}

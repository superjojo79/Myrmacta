package be.myrmacta.infrastructure.connector.contract;

import be.myrmacta.domain.connector.contract.SchemaViolation;
import be.myrmacta.domain.connector.port.out.JsonSchemaValidator;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Validation à l'exécution d'une requête ou d'une réponse contre un schéma du contrat (TODO §158). Les schémas compilés sont
 * mis en cache par clé (empreinte de la révision + partie de l'opération), bornés à 512 entrées. Un écart ne porte que le chemin
 * et le mot-clé violé, jamais la valeur (D-CONTRACT-NO-VALUE) : les messages de la bibliothèque peuvent citer la valeur.
 */
@Component
public class NetworkntJsonSchemaValidator implements JsonSchemaValidator {

    private static final int CACHE_SIZE = 512;

    private final ObjectMapper mapper;
    private final JsonSchemaCompiler compiler;
    private final Map<String, Schema> cache = java.util.Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Schema> eldest) {
                    return size() > CACHE_SIZE;
                }
            });

    public NetworkntJsonSchemaValidator(ObjectMapper mapper) {
        this.mapper = mapper;
        this.compiler = new JsonSchemaCompiler(mapper);
    }

    @Override
    public List<SchemaViolation> validate(
            String cacheKey, Map<String, Map<String, Object>> named, Map<String, Object> schema, Object value) {
        return run(cacheKey, named, schema, mapper.valueToTree(value));
    }

    @Override
    public List<SchemaViolation> validateJsonText(
            String cacheKey, Map<String, Map<String, Object>> named, Map<String, Object> schema, String json) {
        JsonNode node;
        try {
            node = mapper.readTree(json == null ? "" : json);
        } catch (JacksonException e) {
            return List.of(new SchemaViolation("$", "not valid JSON"));
        }
        if (node == null || node.isMissingNode()) {
            return List.of(new SchemaViolation("$", "not valid JSON"));
        }
        return run(cacheKey, named, schema, node);
    }

    private List<SchemaViolation> run(
            String cacheKey, Map<String, Map<String, Object>> named, Map<String, Object> schema, JsonNode node) {
        Schema compiled = cache.computeIfAbsent(cacheKey, key -> compiler.compile(named, schema));
        List<Error> errors = compiled.validate(node);
        List<SchemaViolation> violations = new ArrayList<>();
        for (Error error : errors) {
            if (violations.size() >= MAX_VIOLATIONS) {
                break;
            }
            String keyword = error.getKeyword() == null ? "schema" : error.getKeyword();
            String property = "required".equals(keyword) && error.getProperty() != null ? " (" + error.getProperty() + ")" : "";
            violations.add(new SchemaViolation(jsonPath(String.valueOf(error.getInstanceLocation())), keyword + property));
        }
        return violations;
    }

    /**
     * Chemin d'un écart en notation {@code $.a.b[0]}. La bibliothèque rend un pointeur JSON ({@code /a/b/0}) ou déjà un chemin
     * ({@code $.a}) selon sa configuration ; les noms de propriété viennent de la valeur validée (une réponse du service) : ils
     * sont bornés et réduits aux caractères imprimables.
     */
    static String jsonPath(String location) {
        if (location == null || location.isEmpty() || "/".equals(location) || "$".equals(location)) {
            return "$";
        }
        if (location.startsWith("$")) {
            return location.length() > 200 ? location.substring(0, 200) : location;
        }
        StringBuilder path = new StringBuilder("$");
        for (String raw : location.substring(location.startsWith("/") ? 1 : 0).split("/", -1)) {
            String segment = raw.replace("~1", "/").replace("~0", "~");
            if (!segment.isEmpty() && segment.chars().allMatch(Character::isDigit)) {
                path.append('[').append(segment).append(']');
            } else {
                String safe = segment.length() > 64 ? segment.substring(0, 64) : segment;
                path.append('.').append(safe.replaceAll("[^\\p{Print}]", "?"));
            }
            if (path.length() > 200) {
                return path.substring(0, 200);
            }
        }
        return path.toString();
    }
}

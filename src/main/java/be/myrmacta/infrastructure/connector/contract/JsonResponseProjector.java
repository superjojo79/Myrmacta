package be.myrmacta.infrastructure.connector.contract;

import be.myrmacta.domain.connector.port.out.ResponseProjector;
import be.myrmacta.domain.connector.port.out.ResponseTooComplexException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Réduction d'une réponse JSON à son schéma. Les propriétés d'un objet sont celles de son schéma, de ses {@code allOf},
 * {@code oneOf} et {@code anyOf} (union) et des {@code $ref} {@code #/schemas/Nom} rencontrés ; un objet sans propriété déclarée
 * devient {@code {}}, un tableau sans {@code items} devient {@code []}. Les valeurs simples sont gardées là où le schéma
 * nomme leur propriété. Profondeur et nombre de nœuds sont bornés (un {@code $ref} circulaire s'arrête à la profondeur).
 */
@Component
public class JsonResponseProjector implements ResponseProjector {

    private static final String REF_PREFIX = "#/schemas/";

    private final ObjectMapper mapper;
    private final ObjectReader exact;

    public JsonResponseProjector(ObjectMapper mapper) {
        this.mapper = mapper;
        // les décimaux gardent toute leur précision (montants) : pas de passage par double
        this.exact = mapper.readerFor(JsonNode.class).with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    @Override
    public String project(Map<String, Map<String, Object>> named, Map<String, Object> schema, String json) {
        JsonNode root;
        try {
            root = exact.readTree(json == null ? "" : json);
        } catch (JacksonException e) {
            throw new IllegalArgumentException("the answer is not valid JSON");
        }
        if (root == null || root.isMissingNode()) {
            throw new IllegalArgumentException("the answer is not valid JSON");
        }
        int[] budget = {MAX_NODES};
        return mapper.writeValueAsString(walk(root, List.of(schema), named, 0, budget));
    }

    private JsonNode walk(JsonNode node, List<Map<String, Object>> schemas, Map<String, Map<String, Object>> named, int depth, int[] budget) {
        if (depth > MAX_DEPTH || --budget[0] < 0) {
            throw new ResponseTooComplexException("the answer is too deep or too large");
        }
        List<Map<String, Object>> parts = new ArrayList<>();
        for (Map<String, Object> schema : schemas) {
            flatten(schema, named, parts, 0);
        }
        if (node.isObject()) {
            ObjectNode out = mapper.createObjectNode();
            Map<String, List<Map<String, Object>>> properties = new LinkedHashMap<>();
            for (Map<String, Object> part : parts) {
                if (part.get("properties") instanceof Map<?, ?> declared) {
                    declared.forEach((name, sub) -> {
                        if (name instanceof String key && sub instanceof Map<?, ?> subSchema) {
                            properties.computeIfAbsent(key, k -> new ArrayList<>()).add(cast(subSchema));
                        }
                    });
                }
            }
            node.properties().forEach(entry -> {
                List<Map<String, Object>> sub = properties.get(entry.getKey());
                if (sub != null) {
                    out.set(entry.getKey(), walk(entry.getValue(), sub, named, depth + 1, budget));
                }
            });
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = mapper.createArrayNode();
            List<Map<String, Object>> items = new ArrayList<>();
            for (Map<String, Object> part : parts) {
                if (part.get("items") instanceof Map<?, ?> itemSchema) {
                    items.add(cast(itemSchema));
                }
            }
            if (!items.isEmpty()) {
                node.forEach(element -> out.add(walk(element, items, named, depth + 1, budget)));
            }
            return out;
        }
        return node;
    }

    /** Déplie {@code $ref}, {@code allOf}, {@code oneOf} et {@code anyOf} en une liste de schémas « feuilles ». */
    private void flatten(Map<String, Object> schema, Map<String, Map<String, Object>> named, List<Map<String, Object>> out, int depth) {
        if (depth > MAX_DEPTH || out.size() > MAX_SCHEMA_PARTS) {
            throw new ResponseTooComplexException("the schema is too deep or too large");
        }
        out.add(schema);
        if (schema.get("$ref") instanceof String ref && ref.startsWith(REF_PREFIX)) {
            Map<String, Object> target = named.get(ref.substring(REF_PREFIX.length()));
            if (target != null) {
                flatten(target, named, out, depth + 1);
            }
        }
        for (String keyword : List.of("allOf", "oneOf", "anyOf")) {
            if (schema.get(keyword) instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof Map<?, ?> sub) {
                        flatten(cast(sub), named, out, depth + 1);
                    }
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }
}

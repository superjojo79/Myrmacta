package be.myrmacta.domain.connector.contract;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Gabarit de valeur tiré d'un schéma du contrat (TODO §158, aide à la conception) : propriétés obligatoires seulement,
 * valeur neutre par type, première valeur d'une énumération. Sert à pré-remplir {@code connectorRequest}; ce n'est pas une
 * valeur valide garantie (motifs, bornes non résolus), seulement une forme.
 */
public final class SchemaSkeleton {

    private static final int MAX_DEPTH = 6;

    private SchemaSkeleton() {}

    public static Object of(Map<String, Object> schema, Map<String, Map<String, Object>> named) {
        return build(schema, named, 0);
    }

    @SuppressWarnings("unchecked")
    private static Object build(Object node, Map<String, Map<String, Object>> named, int depth) {
        if (!(node instanceof Map<?, ?> raw) || depth > MAX_DEPTH) {
            return null;
        }
        Map<String, Object> schema = (Map<String, Object>) raw;
        if (schema.get("$ref") instanceof String ref && ref.startsWith(ContractRules.REF_PREFIX)) {
            return build(named.get(ref.substring(ContractRules.REF_PREFIX.length())), named, depth + 1);
        }
        if (schema.get("const") != null) {
            return schema.get("const");
        }
        if (schema.get("enum") instanceof List<?> values && !values.isEmpty()) {
            return values.get(0);
        }
        for (String combinator : List.of("allOf", "oneOf", "anyOf")) {
            if (schema.get(combinator) instanceof List<?> parts && !parts.isEmpty()) {
                return build(parts.get(0), named, depth + 1);
            }
        }
        Object type = schema.get("type") instanceof List<?> types
                ? types.stream().filter(t -> !"null".equals(t)).map(Object.class::cast).findFirst().orElse("null")
                : schema.get("type");
        if (type == null && schema.get("properties") != null) {
            type = "object";
        }
        if (type instanceof String t) {
            switch (t) {
                case "object" -> {
                    Map<String, Object> result = new LinkedHashMap<>();
                    Object properties = schema.get("properties");
                    if (schema.get("required") instanceof List<?> required && properties instanceof Map<?, ?> rawProps) {
                        Map<Object, Object> props = (Map<Object, Object>) rawProps;
                        for (Object name : required) {
                            if (name instanceof String key) {
                                result.put(key, build(props.get(key), named, depth + 1));
                            }
                        }
                    }
                    return result;
                }
                case "array" -> {
                    return new ArrayList<>();
                }
                case "string" -> {
                    return "";
                }
                case "integer", "number" -> {
                    return 0;
                }
                case "boolean" -> {
                    return false;
                }
                default -> {
                    return null;
                }
            }
        }
        return null;
    }
}

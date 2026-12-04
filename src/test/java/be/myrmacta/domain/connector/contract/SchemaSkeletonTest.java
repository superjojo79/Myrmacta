package be.myrmacta.domain.connector.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SchemaSkeletonTest {

    @Test
    void keepsRequiredPropertiesOnlyAndFollowsReferences() {
        Map<String, Map<String, Object>> named = Map.of("Address", Map.of(
                "type", "object", "properties", Map.of("zip", Map.of("type", "integer")), "required", List.of("zip")));
        Map<String, Object> schema = Map.of(
                "type", "object",
                "required", List.of("name", "address", "kind", "tags", "active"),
                "properties", Map.of(
                        "name", Map.of("type", List.of("string", "null")),
                        "address", Map.of("$ref", "#/schemas/Address"),
                        "kind", Map.of("enum", List.of("A", "B")),
                        "tags", Map.of("type", "array"),
                        "active", Map.of("type", "boolean"),
                        "optional", Map.of("type", "string")));

        assertThat(SchemaSkeleton.of(schema, named)).isEqualTo(Map.of(
                "name", "", "address", Map.of("zip", 0), "kind", "A", "tags", List.of(), "active", false));
    }

    @Test
    void stopsOnRecursionDepth() {
        Map<String, Map<String, Object>> named = Map.of("Loop", Map.of("$ref", "#/schemas/Loop"));

        assertThat(SchemaSkeleton.of(Map.of("$ref", "#/schemas/Loop"), named)).isNull();
    }
}

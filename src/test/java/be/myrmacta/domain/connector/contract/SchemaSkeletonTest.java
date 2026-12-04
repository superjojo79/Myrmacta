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

    @Test
    void coversEveryTypeConstEnumAndCombinator() {
        Map<String, Map<String, Object>> none = Map.of();

        assertThat(SchemaSkeleton.of(Map.of("const", "x"), none)).isEqualTo("x");
        assertThat(SchemaSkeleton.of(Map.of("enum", List.of(3, 4)), none)).isEqualTo(3);
        assertThat(SchemaSkeleton.of(Map.of("oneOf", List.of(Map.of("type", "boolean"))), none)).isEqualTo(false);
        assertThat(SchemaSkeleton.of(Map.of("anyOf", List.of(Map.of("type", "string"))), none)).isEqualTo("");
        assertThat(SchemaSkeleton.of(Map.of("allOf", List.of(Map.of("type", "number"))), none)).isEqualTo(0);
        assertThat(SchemaSkeleton.of(Map.of("type", List.of("null", "string")), none)).isEqualTo("");
        assertThat(SchemaSkeleton.of(Map.of("type", List.of("null")), none)).isNull();
        assertThat(SchemaSkeleton.of(Map.of("type", "null"), none)).isNull();
        assertThat(SchemaSkeleton.of(Map.of("type", "array"), none)).isEqualTo(List.of());
        assertThat(SchemaSkeleton.of(Map.of("type", "integer"), none)).isEqualTo(0);
        assertThat(SchemaSkeleton.of(Map.of("properties", Map.of()), none)).isEqualTo(Map.of());
        assertThat(SchemaSkeleton.of(Map.of(), none)).isNull();
        assertThat(SchemaSkeleton.of(null, none)).isNull();
        assertThat(SchemaSkeleton.of(Map.of("type", "object", "required", List.of("a")), none)).isEqualTo(Map.of());
    }

    @Test
    void nestingIsBoundedButShallowNestingIsKept() {
        Map<String, Object> schema = Map.of("type", "string");
        for (int i = 0; i < 12; i++) {
            schema = Map.of("type", "object", "required", List.of("p"), "properties", Map.of("p", schema));
        }
        Object value = SchemaSkeleton.of(schema, Map.of());
        int depth = 0;
        while (value instanceof Map<?, ?> map && !map.isEmpty()) {
            value = map.get("p");
            depth++;
        }

        assertThat(depth).isBetween(6, 8);
        assertThat(SchemaSkeleton.of(Map.of("type", "object", "required", List.of("p"),
                "properties", Map.of("p", Map.of("type", "string"))), Map.of())).isEqualTo(Map.of("p", ""));
    }
}


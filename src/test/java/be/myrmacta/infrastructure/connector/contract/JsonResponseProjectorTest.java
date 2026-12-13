package be.myrmacta.infrastructure.connector.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.connector.port.out.ResponseProjector;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class JsonResponseProjectorTest {

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final JsonResponseProjector projector = new JsonResponseProjector(mapper);

    private String project(Map<String, Map<String, Object>> named, Map<String, Object> schema, String json) {
        return projector.project(named, schema, json);
    }

    private static Map<String, Object> obj(Map<String, Object> properties) {
        return Map.of("type", "object", "properties", properties);
    }

    @Test
    void keepsDeclaredPropertiesAndDropsTheOthersAtAnyDepth() {
        Map<String, Object> schema = obj(Map.of("name", Map.of("type", "string"), "address", obj(Map.of("city", Map.of("type", "string")))));
        String json = "{\"name\":\"A\",\"iban\":\"BE00\",\"address\":{\"city\":\"B\",\"street\":\"S\"}}";
        assertThat(project(Map.of(), schema, json)).isEqualTo("{\"name\":\"A\",\"address\":{\"city\":\"B\"}}");
    }

    @Test
    void anObjectWithoutDeclaredPropertiesBecomesEmpty() {
        assertThat(project(Map.of(), Map.of("type", "object"), "{\"a\":1}")).isEqualTo("{}");
        assertThat(project(Map.of(), Map.of(), "{\"a\":1}")).isEqualTo("{}");
    }

    @Test
    void arraysAreProjectedItemByItemAndWithoutItemsBecomeEmpty() {
        Map<String, Object> schema = Map.of("type", "array", "items", obj(Map.of("id", Map.of("type", "integer"))));
        assertThat(project(Map.of(), schema, "[{\"id\":1,\"x\":2},{\"id\":3}]")).isEqualTo("[{\"id\":1},{\"id\":3}]");
        assertThat(project(Map.of(), Map.of("type", "array"), "[1,2]")).isEqualTo("[]");
    }

    @Test
    void scalarsAtTheRootAreKept() {
        assertThat(project(Map.of(), Map.of("type", "string"), "\"x\"")).isEqualTo("\"x\"");
        assertThat(project(Map.of(), Map.of("type", "integer"), "7")).isEqualTo("7");
        assertThat(project(Map.of(), Map.of("type", "object"), "null")).isEqualTo("null");
    }

    @Test
    void followsContractRefs() {
        Map<String, Map<String, Object>> named = Map.of("Client", obj(Map.of("id", Map.of("type", "string"))));
        Map<String, Object> schema = obj(Map.of("client", Map.of("$ref", "#/schemas/Client")));
        assertThat(project(named, schema, "{\"client\":{\"id\":\"1\",\"x\":2},\"y\":3}")).isEqualTo("{\"client\":{\"id\":\"1\"}}");
    }

    @Test
    void anUnknownOrForeignRefDeclaresNothing() {
        Map<String, Object> schema = obj(Map.of("a", Map.of("$ref", "#/schemas/Missing"), "b", Map.of("$ref", "http://example.org/x")));
        assertThat(project(Map.of(), schema, "{\"a\":{\"k\":1},\"b\":{\"k\":2}}")).isEqualTo("{\"a\":{},\"b\":{}}");
    }

    @Test
    void unionsMergeTheirProperties() {
        Map<String, Object> schema = Map.of(
                "allOf", List.of(obj(Map.of("a", Map.of("type", "integer")))),
                "oneOf", List.of(obj(Map.of("b", Map.of("type", "integer"))), obj(Map.of("c", Map.of("type", "integer")))),
                "anyOf", List.of(obj(Map.of("d", Map.of("type", "integer")))));
        assertThat(project(Map.of(), schema, "{\"a\":1,\"b\":2,\"c\":3,\"d\":4,\"e\":5}")).isEqualTo("{\"a\":1,\"b\":2,\"c\":3,\"d\":4}");
    }

    @Test
    void thePropertyDeclaredTwiceKeepsTheUnionOfItsSubSchemas() {
        Map<String, Object> schema = Map.of("allOf", List.of(
                obj(Map.of("p", obj(Map.of("x", Map.of("type", "integer"))))),
                obj(Map.of("p", obj(Map.of("y", Map.of("type", "integer")))))));
        assertThat(project(Map.of(), schema, "{\"p\":{\"x\":1,\"y\":2,\"z\":3}}")).isEqualTo("{\"p\":{\"x\":1,\"y\":2}}");
    }

    @Test
    void aCircularRefStopsAtTheDepthLimit() {
        Map<String, Map<String, Object>> named = Map.of("Node", obj(Map.of("next", Map.of("$ref", "#/schemas/Node"))));
        StringBuilder json = new StringBuilder();
        int depth = ResponseProjector.MAX_DEPTH + 2;
        for (int i = 0; i < depth; i++) {
            json.append("{\"next\":");
        }
        json.append("{}").append("}".repeat(depth));
        assertThatThrownBy(() -> project(named, Map.of("$ref", "#/schemas/Node"), json.toString()))
                .isInstanceOf(be.myrmacta.domain.connector.port.out.ResponseTooComplexException.class);
    }

    @Test
    void theDepthLimitIsExact() {
        Map<String, Map<String, Object>> named = Map.of("Node", obj(Map.of("next", Map.of("$ref", "#/schemas/Node"))));
        assertThat(project(named, Map.of("$ref", "#/schemas/Node"), nested(ResponseProjector.MAX_DEPTH))).isNotEmpty();
        assertThatThrownBy(() -> project(named, Map.of("$ref", "#/schemas/Node"), nested(ResponseProjector.MAX_DEPTH + 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static String nested(int levels) {
        return "{\"next\":".repeat(levels) + "{}" + "}".repeat(levels);
    }

    @Test
    void theNodeBudgetIsExact() {
        Map<String, Object> schema = Map.of("type", "array", "items", Map.of("type", "integer"));
        String ok = "[" + "1,".repeat(ResponseProjector.MAX_NODES - 2) + "1]";
        assertThat(project(Map.of(), schema, ok)).startsWith("[1");
        String tooMany = "[" + "1,".repeat(ResponseProjector.MAX_NODES - 1) + "1]";
        assertThatThrownBy(() -> project(Map.of(), schema, tooMany)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void textThatIsNotJsonIsRefusedWithoutEchoingIt() {
        for (String text : new String[] {"", "  ", "{not json secret", null}) {
            assertThatThrownBy(() -> project(Map.of(), Map.of("type", "object"), text))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageNotContaining("secret");
        }
    }

    @Test
    void arrayNestingDepthLimitIsExact() {
        Map<String, Map<String, Object>> named = Map.of("A", Map.of("type", "array", "items", Map.of("$ref", "#/schemas/A")));
        Map<String, Object> root = Map.of("$ref", "#/schemas/A");
        assertThat(project(named, root, "[".repeat(ResponseProjector.MAX_DEPTH) + "]".repeat(ResponseProjector.MAX_DEPTH))).isNotEmpty();
        assertThatThrownBy(() -> project(named, root,
                "[".repeat(ResponseProjector.MAX_DEPTH + 2) + "]".repeat(ResponseProjector.MAX_DEPTH + 2)))
                .isInstanceOf(be.myrmacta.domain.connector.port.out.ResponseTooComplexException.class);
    }

    @Test
    void theRefChainLengthIsBoundedExactly() {
        for (int length : new int[] {ResponseProjector.MAX_DEPTH - 1, ResponseProjector.MAX_DEPTH}) {
            Map<String, Map<String, Object>> named = new java.util.LinkedHashMap<>();
            for (int i = 0; i < length; i++) {
                named.put("S" + i, Map.of("$ref", "#/schemas/S" + (i + 1)));
            }
            named.put("S" + length, obj(Map.of("a", Map.of("type", "integer"))));
            Map<String, Object> root = Map.of("$ref", "#/schemas/S0");
            if (length == ResponseProjector.MAX_DEPTH - 1) {
                assertThat(project(named, root, "{\"a\":1,\"b\":2}")).isEqualTo("{\"a\":1}");
            } else {
                assertThatThrownBy(() -> project(named, root, "{\"a\":1}"))
                        .isInstanceOf(be.myrmacta.domain.connector.port.out.ResponseTooComplexException.class);
            }
        }
    }

    @Test
    void theSchemaPartsBoundIsExact() {
        for (int parts : new int[] {ResponseProjector.MAX_SCHEMA_PARTS, ResponseProjector.MAX_SCHEMA_PARTS + 1}) {
            List<Object> all = new java.util.ArrayList<>();
            for (int i = 0; i < parts; i++) {
                all.add(Map.of("type", "object"));
            }
            Map<String, Object> schema = Map.of("allOf", all);
            if (parts == ResponseProjector.MAX_SCHEMA_PARTS) {
                assertThat(project(Map.of(), schema, "{}")).isEqualTo("{}");
            } else {
                assertThatThrownBy(() -> project(Map.of(), schema, "{}"))
                        .isInstanceOf(be.myrmacta.domain.connector.port.out.ResponseTooComplexException.class);
            }
        }
    }

    @Test
    void shapesThatDeclareNoFieldNeverLetDataThrough() {
        assertThat(project(Map.of(), Map.of("type", "object", "additionalProperties", true), "{\"a\":1}")).isEqualTo("{}");
        assertThat(project(Map.of(), Map.of("type", "object", "additionalProperties", Map.of("type", "integer")), "{\"a\":1}")).isEqualTo("{}");
        assertThat(project(Map.of(), Map.of("type", "object", "patternProperties", Map.of("^a", Map.of("type", "integer"))), "{\"a\":1}")).isEqualTo("{}");
        assertThat(project(Map.of(), Map.of("type", "array", "prefixItems", List.of(Map.of("type", "integer"))), "[1]")).isEqualTo("[]");
        assertThat(project(Map.of(), Map.of("type", "array", "items", true), "[1]")).isEqualTo("[]");
        assertThat(project(Map.of(), Map.of("type", "array", "items", List.of(Map.of("type", "integer"))), "[1]")).isEqualTo("[]");
        assertThat(project(Map.of(), Map.of("type", List.of("object", "null"), "properties", Map.of("a", Map.of("type", "integer"))), "{\"a\":1,\"b\":2}")).isEqualTo("{\"a\":1}");
    }

    @Test
    void nestedArraysAndNullsAreProjected() {
        Map<String, Object> inner = Map.of("type", "array", "items", obj(Map.of("a", Map.of("type", "integer"))));
        Map<String, Object> schema = Map.of("type", "array", "items", inner);
        assertThat(project(Map.of(), schema, "[[{\"a\":1,\"b\":2}],[]]")).isEqualTo("[[{\"a\":1}],[]]");
        assertThat(project(Map.of(), obj(Map.of("a", obj(Map.of("x", Map.of("type", "integer"))))), "{\"a\":null,\"b\":1}")).isEqualTo("{\"a\":null}");
    }

    @Test
    void siblingKeysOfARefAreStillHonoured() {
        Map<String, Map<String, Object>> named = Map.of("C", obj(Map.of("id", Map.of("type", "string"))));
        Map<String, Object> schema = Map.of("$ref", "#/schemas/C", "properties", Map.of("extra", Map.of("type", "string")));
        assertThat(project(named, schema, "{\"id\":\"1\",\"extra\":\"e\",\"x\":1}")).isEqualTo("{\"id\":\"1\",\"extra\":\"e\"}");
    }

    @Test
    void unionNestingDepthIsBoundedExactly() {
        for (int levels : new int[] {ResponseProjector.MAX_DEPTH, ResponseProjector.MAX_DEPTH + 1}) {
            Map<String, Object> schema = obj(Map.of("a", Map.of("type", "integer")));
            for (int i = 0; i < levels; i++) {
                schema = Map.of("allOf", List.of(schema));
            }
            Map<String, Object> root = schema;
            if (levels == ResponseProjector.MAX_DEPTH) {
                assertThat(project(Map.of(), root, "{\"a\":1,\"b\":2}")).isEqualTo("{\"a\":1}");
            } else {
                assertThatThrownBy(() -> project(Map.of(), root, "{\"a\":1}"))
                        .isInstanceOf(be.myrmacta.domain.connector.port.out.ResponseTooComplexException.class);
            }
        }
    }

    @Test
    void decimalsKeepAllTheirDigits() {
        Map<String, Object> schema = obj(Map.of("amount", Map.of("type", "number")));
        assertThat(project(Map.of(), schema, "{\"amount\":12345678901234567890.123456789}"))
                .contains("12345678901234567890.123456789");
        assertThat(project(Map.of(), schema, "{\"amount\":0.1000000000000000055511151231257827}"))
                .contains("0.1000000000000000055511151231257827");
    }
}

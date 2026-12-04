package be.myrmacta.infrastructure.connector.contract;

import static org.assertj.core.api.Assertions.assertThat;

import be.myrmacta.domain.connector.contract.SchemaViolation;
import be.myrmacta.domain.connector.port.out.JsonSchemaValidator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** TODO §158 (D-CONTRACT-NO-VALUE) : chemins en notation $.a[0].b, jamais la valeur, au plus 20 écarts. */
class NetworkntJsonSchemaValidatorTest {

    private final NetworkntJsonSchemaValidator validator = new NetworkntJsonSchemaValidator(JsonMapper.builder().build());

    private static final Map<String, Object> SCHEMA = Map.of(
            "type", "object",
            "required", List.of("id"),
            "properties", Map.of(
                    "id", Map.of("type", "string", "maxLength", 3),
                    "tags", Map.of("type", "array", "items", Map.of("type", "integer"))));

    @Test
    void jsonPath_convertsPointersAndEscapesSegments() {
        assertThat(NetworkntJsonSchemaValidator.jsonPath("")).isEqualTo("$");
        assertThat(NetworkntJsonSchemaValidator.jsonPath("/")).isEqualTo("$");
        assertThat(NetworkntJsonSchemaValidator.jsonPath("/a/b/0/c")).isEqualTo("$.a.b[0].c");
        assertThat(NetworkntJsonSchemaValidator.jsonPath("/a~1b")).isEqualTo("$.a/b");
        assertThat(NetworkntJsonSchemaValidator.jsonPath("$.a[0]")).isEqualTo("$.a[0]");
        assertThat(NetworkntJsonSchemaValidator.jsonPath("/" + "x".repeat(500))).hasSizeLessThanOrEqualTo(200);
    }

    @Test
    void violations_nameThePathAndTheKeywordButNeverTheValue() {
        String secret = "S3CRET-NISS-85010112345";
        List<SchemaViolation> violations = validator.validate("k1", Map.of(), SCHEMA, Map.of("id", secret, "tags", List.of(1, "x")));

        assertThat(violations).extracting(SchemaViolation::path).containsExactlyInAnyOrder("$.id", "$.tags[1]");
        assertThat(violations).extracting(SchemaViolation::rule).containsExactlyInAnyOrder("maxLength", "type");
        assertThat(violations.toString()).doesNotContain(secret);
    }

    @Test
    void aMissingRequiredPropertyIsNamed() {
        assertThat(validator.validate("k2", Map.of(), SCHEMA, Map.of()))
                .containsExactly(new SchemaViolation("$", "required (id)"));
    }

    @Test
    void aTextThatIsNotJsonIsAViolation_andAValidOneIsNot() {
        assertThat(validator.validateJsonText("k3", Map.of(), SCHEMA, "<html>oops</html>"))
                .containsExactly(new SchemaViolation("$", "not valid JSON"));
        assertThat(validator.validateJsonText("k3", Map.of(), SCHEMA, "")).hasSize(1);
        assertThat(validator.validateJsonText("k3", Map.of(), SCHEMA, "{\"id\":\"ab\"}")).isEmpty();
    }

    @Test
    void theNumberOfViolationsIsBounded() {
        Map<String, Object> schema = Map.of("type", "array", "items", Map.of("type", "string"));
        List<Object> numbers = java.util.stream.IntStream.range(0, 500).<Object>mapToObj(i -> i).toList();

        assertThat(validator.validate("k4", Map.of(), schema, numbers)).hasSize(JsonSchemaValidator.MAX_VIOLATIONS);
    }
}

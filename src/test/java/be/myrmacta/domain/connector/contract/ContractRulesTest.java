package be.myrmacta.domain.connector.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** TODO §158 (D-CONTRACT-SUBSET, D-CONTRACT-LIMITS). */
public class ContractRulesTest {

    static Map<String, Object> object(Map<String, Object> properties, String... required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        if (required.length > 0) {
            schema.put("required", List.of(required));
        }
        return schema;
    }

    public static ConnectorOperation createUser() {
        return new ConnectorOperation(
                "createUser",
                "POST",
                "/users",
                "Create a user",
                null,
                null,
                null,
                new BodySpec(
                        "application/json",
                        object(Map.of("name", Map.of("type", "string"), "email", Map.of("type", "string", "format", "email")), "name")),
                Map.of("201", new BodySpec("application/json", object(Map.of("id", Map.of("type", "string")), "id")),
                        "204", new BodySpec("application/json", null)));
    }

    public static ConnectorOperation getUser() {
        return new ConnectorOperation(
                "getUser",
                "GET",
                "/users/{id}",
                null,
                object(Map.of("id", Map.of("type", "string")), "id"),
                object(Map.of("$expand", Map.of("type", "string"))),
                object(Map.of("X-Api-Version", Map.of("type", "string"))),
                null,
                Map.of("200", new BodySpec("application/json", Map.of("$ref", "#/schemas/User"))));
    }

    public static ContractDraft valid() {
        return new ContractDraft(
                Map.of("User", object(Map.of("id", Map.of("type", "string")), "id")), List.of(createUser(), getUser()));
    }

    private static ConnectorOperation with(String method, String path, Map<String, Object> pathParams, BodySpec body) {
        return new ConnectorOperation("op", method, path, null, pathParams, null, null, body, Map.of());
    }

    private static ContractDraft one(ConnectorOperation op) {
        return new ContractDraft(Map.of(), List.of(op));
    }

    @Test
    void validContract_isAccepted() {
        assertThatCode(() -> ContractRules.validate(valid())).doesNotThrowAnyException();
    }

    @Test
    void noOperation_isRefused() {
        assertThatThrownBy(() -> ContractRules.validate(new ContractDraft(Map.of(), List.of())))
                .isInstanceOf(ConnectorValidationException.class)
                .hasMessageContaining("at least one operation");
    }

    @Test
    void duplicateOperationId_isRefused() {
        assertThatThrownBy(() -> ContractRules.validate(new ContractDraft(Map.of("User", Map.of("type", "object")),
                        List.of(getUser(), getUser()))))
                .hasMessageContaining("duplicate operationId");
    }

    @Test
    void invalidOperationIdAndMethod_areRefused() {
        assertThatThrownBy(() -> ContractRules.validate(one(new ConnectorOperation(
                        "1bad", "GET", "/x", null, null, null, null, null, Map.of()))))
                .hasMessageContaining("operationId");
        assertThatThrownBy(() -> ContractRules.validate(one(with("TRACE", "/x", null, null))))
                .hasMessageContaining("method");
    }

    @Test
    void bodyOnGetOrDelete_isRefused() {
        BodySpec body = new BodySpec("application/json", Map.of("type", "object"));
        assertThatThrownBy(() -> ContractRules.validate(one(with("GET", "/x", null, body))))
                .hasMessageContaining("does not accept a body");
        assertThatThrownBy(() -> ContractRules.validate(one(with("DELETE", "/x", null, body))))
                .hasMessageContaining("does not accept a body");
    }

    @Test
    void onlyJsonBodies_areAccepted() {
        assertThatThrownBy(() -> ContractRules.validate(one(
                        with("POST", "/x", null, new BodySpec("application/xml", Map.of("type", "object"))))))
                .hasMessageContaining("application/json");
    }

    @Test
    void pathTemplate_rules() {
        for (String bad : List.of("users", "/a//b", "/a/../b", "/a/./b", "/a?x=1", "/a b", "/a/{id", "/a/{1x}", "/a%2Fb", "/a\\b")) {
            assertThatThrownBy(() -> ContractRules.validate(one(with("GET", bad, null, null))))
                    .as(bad)
                    .isInstanceOf(ConnectorValidationException.class);
        }
        assertThatCode(() -> ContractRules.validate(one(with("GET", "/", null, null)))).doesNotThrowAnyException();
        assertThatCode(() -> ContractRules.validate(one(with("GET", "/a/b/", null, null)))).doesNotThrowAnyException();
    }

    @Test
    void pathMarkers_andPathParams_mustMatchBothWays() {
        assertThatThrownBy(() -> ContractRules.validate(one(with("GET", "/users/{id}", null, null))))
                .hasMessageContaining("pathParams");
        assertThatThrownBy(() -> ContractRules.validate(one(with("GET", "/users/{id}",
                        object(Map.of("other", Map.of("type", "string")), "other"), null))))
                .hasMessageContaining("no {other} marker");
        assertThatThrownBy(() -> ContractRules.validate(one(with("GET", "/users/{id}",
                        object(Map.of("id", Map.of("type", "string"))), null))))
                .hasMessageContaining("required");
        assertThatThrownBy(() -> ContractRules.validate(one(with("GET", "/u/{id}/{id}",
                        object(Map.of("id", Map.of("type", "string")), "id"), null))))
                .hasMessageContaining("twice");
    }

    @Test
    void managedHeaders_cannotBeDeclared() {
        for (String header : List.of("Authorization", "host", "Content-Type", "Proxy-Foo", "Transfer-Encoding", "Cookie")) {
            ConnectorOperation op = new ConnectorOperation("op", "GET", "/x", null, null, null,
                    object(Map.of(header, Map.of("type", "string"))), null, Map.of());
            assertThatThrownBy(() -> ContractRules.validate(one(op))).as(header).hasMessageContaining("managed by the platform");
        }
    }

    @Test
    void responseStatus_mustBeThreeDigitsOrDefault() {
        ConnectorOperation op = new ConnectorOperation("op", "GET", "/x", null, null, null, null, null,
                Map.of("20", new BodySpec("application/json", null)));
        assertThatThrownBy(() -> ContractRules.validate(one(op))).hasMessageContaining("status");
        ConnectorOperation ok = new ConnectorOperation("op", "GET", "/x", null, null, null, null, null,
                Map.of("default", new BodySpec("application/json", null)));
        assertThatCode(() -> ContractRules.validate(one(ok))).doesNotThrowAnyException();
    }

    // ---- sous-ensemble JSON Schema ----------------------------------------------------------------------------

    private static void refusesSchema(Map<String, Object> schema, String message) {
        ConnectorOperation op = new ConnectorOperation("op", "POST", "/x", null, null, null, null,
                new BodySpec("application/json", schema), Map.of());
        assertThatThrownBy(() -> ContractRules.validate(one(op))).hasMessageContaining(message);
    }

    @Test
    void keywordsThatReadResourcesOrAreUnknown_areRefused() {
        refusesSchema(Map.of("$schema", "https://json-schema.org/draft/2020-12/schema"), "keyword not supported");
        refusesSchema(Map.of("$id", "https://evil.example/x"), "keyword not supported");
        refusesSchema(Map.of("$anchor", "a"), "keyword not supported");
        refusesSchema(Map.of("$dynamicRef", "#x"), "keyword not supported");
        refusesSchema(Map.of("not", Map.of("type", "string")), "keyword not supported");
        refusesSchema(Map.of("if", Map.of("type", "string")), "keyword not supported");
        refusesSchema(Map.of("default", "secret"), "keyword not supported");
        refusesSchema(Map.of("example", "secret"), "keyword not supported");
    }

    @Test
    void refs_mustBeLocalAndExisting() {
        refusesSchema(Map.of("$ref", "https://evil.example/schema.json"), "reference of the form");
        refusesSchema(Map.of("$ref", "file:///etc/passwd"), "reference of the form");
        refusesSchema(Map.of("$ref", "#/$defs/User"), "reference of the form");
        refusesSchema(Map.of("$ref", "#/schemas/Missing"), "unknown schema");
    }

    @Test
    void cyclicReferences_areRefused() {
        Map<String, Map<String, Object>> schemas = Map.of(
                "A", Map.of("$ref", "#/schemas/B"), "B", Map.of("type", "array", "items", Map.of("$ref", "#/schemas/A")));
        assertThatThrownBy(() -> ContractRules.validate(new ContractDraft(schemas, List.of(getUserWith("A")))))
                .hasMessageContaining("cyclic");
    }

    private static ConnectorOperation getUserWith(String schemaName) {
        return new ConnectorOperation("op", "GET", "/x", null, null, null, null, null,
                Map.of("200", new BodySpec("application/json", Map.of("$ref", "#/schemas/" + schemaName))));
    }

    @Test
    void referenceBomb_isRefusedBeforeItExpands() {
        // Chaque niveau référence deux fois le suivant : 2^20 nœuds une fois développé, 40 schémas à écrire.
        Map<String, Map<String, Object>> schemas = new LinkedHashMap<>();
        for (int i = 0; i < 20; i++) {
            Map<String, Object> next = Map.of("$ref", "#/schemas/L" + (i + 1));
            schemas.put("L" + i, Map.of("type", "object", "properties", Map.of("a", next, "b", next)));
        }
        schemas.put("L20", Map.of("type", "string"));
        assertThatThrownBy(() -> ContractRules.validate(new ContractDraft(schemas, List.of(getUserWith("L0")))))
                .hasMessageContaining("too large");
    }

    @Test
    void deepNesting_isRefused() {
        Map<String, Object> schema = Map.of("type", "string");
        for (int i = 0; i < 20; i++) {
            schema = Map.of("type", "array", "items", schema);
        }
        refusesSchema(schema, "nested more than");
    }

    @Test
    void pattern_isBoundedAndRefusesNestedQuantifiers() {
        refusesSchema(Map.of("type", "string", "pattern", "(a+)+$"), "catastrophic");
        refusesSchema(Map.of("type", "string", "pattern", "(.*a){10}"), "catastrophic");
        refusesSchema(Map.of("type", "string", "pattern", "[a-z"), "invalid regular expression");
        refusesSchema(Map.of("type", "string", "pattern", "a".repeat(300)), "regular expression of 1 to");
        ConnectorOperation ok = new ConnectorOperation("op", "POST", "/x", null, null, null, null,
                new BodySpec("application/json", Map.of("type", "string", "pattern", "^[A-Z]{2}[0-9]{6}$")), Map.of());
        assertThatCode(() -> ContractRules.validate(one(ok))).doesNotThrowAnyException();
    }

    @Test
    void keywordValues_areTypeChecked() {
        refusesSchema(Map.of("type", "strng"), "JSON type");
        refusesSchema(Map.of("type", "string", "maxLength", -1), "non-negative");
        refusesSchema(Map.of("type", "number", "minimum", "1"), "must be a number");
        refusesSchema(Map.of("type", "string", "format", "ssn"), "unsupported format");
        refusesSchema(Map.of("type", "string", "enum", List.of()), "1 to");
        refusesSchema(Map.of("type", "object", "required", "name"), "list");
        refusesSchema(Map.of("oneOf", List.of()), "1 to");
    }

    @Test
    void limits_areEnforced() {
        List<ConnectorOperation> many = new ArrayList<>();
        for (int i = 0; i <= ContractRules.MAX_OPERATIONS; i++) {
            many.add(new ConnectorOperation("op" + i, "GET", "/x" + i, null, null, null, null, null, Map.of()));
        }
        assertThatThrownBy(() -> ContractRules.validate(new ContractDraft(Map.of(), many)))
                .hasMessageContaining("at most " + ContractRules.MAX_OPERATIONS);
    }

    @Test
    void messages_neverEchoAValue() {
        String secret = "s3cr3t-value-0123456789";
        ConnectorOperation op = new ConnectorOperation("op", "POST", "/x", null, null, null, null,
                new BodySpec("application/json", Map.of("type", "string", "enum", List.of(secret), "format", secret)), Map.of());
        assertThatThrownBy(() -> ContractRules.validate(one(op)))
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(secret));
    }

    @Test
    void digest_ignoresKeyOrderAndChangesWithContent() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("type", "object");
        a.put("required", List.of());
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("required", List.of());
        b.put("type", "object");
        ConnectorOperation base = valid().operations().get(0);
        ContractDraft one = new ContractDraft(Map.of("S", a), List.of(base));
        ContractDraft same = new ContractDraft(Map.of("S", b), List.of(base));
        ContractDraft other = new ContractDraft(Map.of("S", Map.of("type", "string")), List.of(base));
        assertThat(ContractDigest.of(one)).isEqualTo(ContractDigest.of(same)).hasSize(64);
        assertThat(ContractDigest.of(other)).isNotEqualTo(ContractDigest.of(one));
    }
}

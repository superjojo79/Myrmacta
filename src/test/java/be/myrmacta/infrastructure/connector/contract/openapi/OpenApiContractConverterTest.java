package be.myrmacta.infrastructure.connector.contract.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ContractRules;
import be.myrmacta.domain.connector.contract.OpenApiImportResult;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** TODO §158, D-CONTRACT-OPENAPI-SUBSET : lecture d'un document OpenAPI, y compris hostile. */
class OpenApiContractConverterTest {

    private final OpenApiContractConverter reader = new OpenApiContractConverter();

    private OpenApiImportResult read(String yaml) {
        return reader.read(yaml.getBytes(StandardCharsets.UTF_8), null, Set.of());
    }

    private static final String PETS = """
            openapi: 3.0.3
            info: {title: Pets, version: "1"}
            servers:
              - url: http://169.254.169.254/latest
            paths:
              /pets/{petId}:
                get:
                  operationId: getPet
                  summary: Lire un animal
                  tags: [pets]
                  parameters:
                    - {name: petId, in: path, required: true, schema: {type: string}}
                    - {name: verbose, in: query, schema: {type: boolean}}
                    - {name: Authorization, in: header, schema: {type: string}}
                    - {name: sid, in: cookie, schema: {type: string}}
                  responses:
                    "200":
                      description: ok
                      content:
                        application/json:
                          schema: {$ref: '#/components/schemas/Pet'}
                    "4XX": {description: erreur}
                    default: {description: autre}
              /pets:
                post:
                  operationId: addPet
                  tags: [admin]
                  requestBody:
                    content:
                      application/json:
                        schema: {$ref: '#/components/schemas/Pet'}
                  responses:
                    "201": {description: créé}
                put:
                  operationId: upload
                  requestBody:
                    content:
                      application/xml:
                        schema: {type: string}
                  responses:
                    "200": {description: ok}
            components:
              securitySchemes:
                key: {type: apiKey, in: header, name: X-Key}
              schemas:
                Pet:
                  type: object
                  required: [name]
                  properties:
                    name: {type: string, example: Rex, pattern: "(a+)+$"}
                    tag: {type: string, nullable: true, format: weird}
                    age: {type: integer, minimum: 0, exclusiveMinimum: true}
                    friend: {$ref: '#/components/schemas/Pet'}
                Unused: {type: string}
            """;

    @Test
    void readsOperationsAndReportsWhatIsDropped() {
        OpenApiImportResult result = read(PETS);

        assertThat(result.draft().operations()).extracting(ConnectorOperation::operationId).containsExactly("getPet", "addPet");
        assertThat(result.skipped()).singleElement().satisfies(s -> {
            assertThat(s.path()).isEqualTo("/pets");
            assertThat(s.method()).isEqualTo("PUT");
        });
        assertThat(result.ignoredServers()).isEqualTo(1);
        assertThat(result.ignoredSecuritySchemes()).isEqualTo(1);
        assertThat(result.draft().schemas()).containsOnlyKeys("Pet");
        assertThat(result.warnings()).anyMatch(w -> w.contains("header Authorization"))
                .anyMatch(w -> w.contains("pattern"))
                .anyMatch(w -> w.contains("format weird"))
                .anyMatch(w -> w.contains("cyclic"))
                .anyMatch(w -> w.contains("4XX"))
                .anyMatch(w -> w.contains("cookie"));
        ContractRules.validate(result.draft());
    }

    @Test
    void convertsOas30SpecificsAndNeverKeepsServerOrSecrets() {
        var pet = read(PETS).draft().schemas().get("Pet");
        @SuppressWarnings("unchecked")
        var props = (java.util.Map<String, java.util.Map<String, Object>>) pet.get("properties");

        assertThat(props.get("tag").get("type")).isEqualTo(java.util.List.of("string", "null"));
        assertThat(props.get("tag")).doesNotContainKey("format");
        assertThat(props.get("age")).containsEntry("exclusiveMinimum", 0).doesNotContainKey("minimum");
        assertThat(props.get("name")).doesNotContainKeys("pattern", "example");
        assertThat(props.get("friend")).isEmpty();
    }

    @Test
    void filtersByTagAndOperationId() {
        byte[] doc = PETS.getBytes(StandardCharsets.UTF_8);

        assertThat(reader.read(doc, "admin", Set.of()).draft().operations()).extracting(ConnectorOperation::operationId)
                .containsExactly("addPet");
        assertThat(reader.read(doc, null, Set.of("getPet")).draft().operations()).hasSize(1);
    }

    @Test
    void readsJson() {
        String json = """
                {"openapi":"3.1.0","paths":{"/ping":{"get":{"operationId":"ping",
                 "responses":{"200":{"content":{"application/json":{"schema":{"type":["string","null"]}}}}}}}}}
                """;

        assertThat(read(json).draft().operations()).singleElement()
                .satisfies(op -> assertThat(op.responses().get("200").schema()).containsEntry("type", java.util.List.of("string", "null")));
    }

    @Test
    void generatesAndDeduplicatesOperationIds() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /a-b: {get: {responses: {"200": {description: x}}}}
                  /a_b: {get: {responses: {"200": {description: x}}}}
                """;

        assertThat(read(yaml).draft().operations()).extracting(ConnectorOperation::operationId)
                .containsExactly("get__a_b", "get__a_b_2");
    }

    @Test
    void refusesRemoteReferences() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /a:
                    get:
                      operationId: a
                      responses:
                        "200":
                          content:
                            application/json:
                              schema: {$ref: 'http://169.254.169.254/x.json#/Pet'}
                """;

        assertThatThrownBy(() -> read(yaml)).isInstanceOf(ConnectorValidationException.class).hasMessageContaining("openapi:");
    }

    @Test
    void refusesRemoteComponentReferenceAndFileReference() {
        for (String ref : new String[] {"file:///etc/passwd", "other.yaml#/components/schemas/X", "#/paths/~1a"}) {
            String yaml = "openapi: 3.0.0\npaths:\n  /a:\n    get:\n      operationId: a\n      responses:\n        '200':\n"
                    + "          content:\n            application/json:\n              schema: {$ref: '" + ref + "'}\n";
            assertThatThrownBy(() -> read(yaml)).as(ref).isInstanceOf(ConnectorValidationException.class);
        }
    }

    @Test
    void refusesYamlAliasBomb() {
        StringBuilder yaml = new StringBuilder("openapi: 3.0.0\nx-a0: &a0 [x,x,x,x,x,x,x,x,x]\n");
        for (int i = 1; i < 12; i++) {
            yaml.append("x-a").append(i).append(": &a").append(i).append(" [");
            for (int j = 0; j < 9; j++) {
                yaml.append(j == 0 ? "" : ",").append("*a").append(i - 1);
            }
            yaml.append("]\n");
        }
        yaml.append("paths: {}\n");

        assertThatThrownBy(() -> read(yaml.toString())).isInstanceOf(ConnectorValidationException.class)
                .hasMessageContaining("unreadable");
    }

    @Test
    void refusesUnsupportedVersionAndNonUtf8AndDuplicateKeys() {
        assertThatThrownBy(() -> read("openapi: 2.0\npaths: {}\n")).isInstanceOf(ConnectorValidationException.class);
        assertThatThrownBy(() -> reader.read(new byte[] {(byte) 0xff, (byte) 0xfe, 1}, null, Set.of()))
                .isInstanceOf(ConnectorValidationException.class);
        assertThatThrownBy(() -> read("openapi: 3.0.0\npaths: {}\npaths: {}\n")).isInstanceOf(ConnectorValidationException.class);
        assertThatThrownBy(() -> read("{\"openapi\":\"3.0.0\",\"paths\":{},\"paths\":{}}")).isInstanceOf(ConnectorValidationException.class);
    }

    @Test
    void doesNotInstantiateYamlTags() {
        String yaml = "openapi: 3.0.0\nx: !!java.lang.ProcessBuilder [[\"touch\", \"/tmp/pwned\"]]\npaths: {}\n";

        assertThatThrownBy(() -> read(yaml)).isInstanceOf(ConnectorValidationException.class);
        assertThat(new java.io.File("/tmp/pwned")).doesNotExist();
    }

    @Test
    void truncatesVeryDeepSchemasInsteadOfRefusing() {
        StringBuilder schema = new StringBuilder("{type: string}");
        for (int i = 0; i < 24; i++) {
            schema.insert(0, "{type: object, properties: {p: ").append("}}");
        }
        String yaml = "openapi: 3.0.0\npaths:\n  /a:\n    get:\n      operationId: a\n      responses:\n        '200':\n"
                + "          content:\n            application/json:\n              schema: " + schema + "\n";

        OpenApiImportResult result = read(yaml);

        assertThat(result.draft().operations()).hasSize(1);
        assertThat(result.warnings()).anyMatch(w -> w.contains("truncated"));
    }

    @Test
    void refusesTooManyOperationsWithAHint() {
        StringBuilder yaml = new StringBuilder("openapi: 3.0.0\npaths:\n");
        for (int i = 0; i < 201; i++) {
            yaml.append("  /p").append(i).append(": {get: {responses: {'200': {description: x}}}}\n");
        }

        assertThatThrownBy(() -> read(yaml.toString())).hasMessageContaining("filter by tag");
    }

    @Test
    void skipsAnOperationWhoseSchemaIsTooLargeOnceExpanded() {
        StringBuilder yaml = new StringBuilder("openapi: 3.0.0\npaths:\n  /a:\n    get:\n      operationId: a\n      responses:\n"
                + "        '200':\n          content:\n            application/json:\n              schema: {$ref: '#/components/schemas/S8'}\n"
                + "  /b:\n    get:\n      operationId: b\n      responses:\n        '200': {description: ok}\ncomponents:\n  schemas:\n");
        yaml.append("    S0: {type: string}\n");
        for (int i = 1; i <= 8; i++) {
            yaml.append("    S").append(i).append(": {type: object, properties: {");
            for (int j = 0; j < 12; j++) {
                yaml.append(j == 0 ? "" : ", ").append("p").append(j).append(": {$ref: '#/components/schemas/S").append(i - 1).append("'}");
            }
            yaml.append("}}\n");
        }

        OpenApiImportResult result = read(yaml.toString());

        assertThat(result.draft().operations()).extracting(ConnectorOperation::operationId).containsExactly("b");
        assertThat(result.skipped()).singleElement().satisfies(s -> assertThat(s.reason()).contains("too large"));
    }

    @Test
    void optionalBodyReadOnlyRequiredAndStatusRangesAreNotStricterThanTheDocument() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /orders/{id}/cancel:
                    post:
                      operationId: cancel
                      parameters: [{name: id, in: path, required: true, schema: {type: string}}]
                      requestBody:
                        content:
                          application/json:
                            schema: {$ref: '#/components/schemas/Order'}
                      responses:
                        "2XX": {description: ok}
                components:
                  schemas:
                    Order:
                      type: object
                      required: [id, reason]
                      properties:
                        id: {type: string, readOnly: true}
                        reason: {type: string}
                """;

        OpenApiImportResult result = read(yaml);
        ConnectorOperation op = result.draft().operations().get(0);

        assertThat(op.requestBody().required()).isFalse();
        assertThat(op.responses()).containsOnlyKeys("default");
        assertThat(result.draft().schemas().get("Order").get("required")).isEqualTo(java.util.List.of("reason"));
    }

    @Test
    void refusesOverlappingAlternationPatternsButKeepsTheOperation() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /a:
                    get:
                      operationId: a
                      responses:
                        "200":
                          content:
                            application/json:
                              schema: {type: string, pattern: "^(a|aa)+$"}
                """;

        OpenApiImportResult result = read(yaml);

        assertThat(result.draft().operations()).hasSize(1);
        assertThat(result.draft().operations().get(0).responses().get("200").schema()).doesNotContainKey("pattern");
        assertThat(ContractRules.acceptablePattern("((a+))+$")).isFalse();
        assertThat(ContractRules.acceptablePattern("^[a-z]{2,8}$")).isTrue();
    }
}

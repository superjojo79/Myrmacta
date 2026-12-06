package be.myrmacta.infrastructure.connector.contract.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ContractRules;
import be.myrmacta.domain.connector.contract.OpenApiImportResult;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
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
        assertThat(reader.read(doc, null, Set.of("getPet")).draft().operations())
                .extracting(ConnectorOperation::operationId).containsExactly("getPet");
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

    private static String doc(String schemaYaml) {
        return "openapi: 3.0.3\npaths:\n  /a:\n    get:\n      operationId: a\n      responses:\n        '200':\n"
                + "          content:\n            application/json:\n              schema:\n"
                + schemaYaml.lines().map(l -> "                " + l).collect(java.util.stream.Collectors.joining("\n")) + "\n";
    }

    private java.util.Map<String, Object> schemaOf(String schemaYaml) {
        return read(doc(schemaYaml)).draft().operations().get(0).responses().get("200").schema();
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepsEverySupportedKeywordWithItsExactValue() {
        var schema = schemaOf("""
                type: object
                title: T
                description: D
                required: [a]
                additionalProperties: false
                properties:
                  a: {type: string, format: email, pattern: "^[a-z]+$", minLength: 1, maxLength: 5, enum: [x, y]}
                  n: {type: integer, minimum: 1, maximum: 9, multipleOf: 2, exclusiveMaximum: true}
                  k: {const: 7}
                  arr: {type: array, items: {type: string}, uniqueItems: true, minItems: 1, maxItems: 3}
                  m: {type: object, additionalProperties: {type: integer}, minProperties: 1, maxProperties: 2}
                  c: {oneOf: [{type: string}, {type: integer}]}
                  d: {anyOf: [{type: string}]}
                  e: {allOf: [{type: boolean}]}
                """);

        var props = (java.util.Map<String, java.util.Map<String, Object>>) schema.get("properties");
        assertThat(schema).containsEntry("type", "object").containsEntry("title", "T").containsEntry("description", "D")
                .containsEntry("required", java.util.List.of("a")).containsEntry("additionalProperties", false);
        assertThat(props.get("a")).isEqualTo(java.util.Map.of("type", "string", "format", "email", "pattern", "^[a-z]+$",
                "minLength", 1, "maxLength", 5, "enum", java.util.List.of("x", "y")));
        assertThat(props.get("n")).isEqualTo(java.util.Map.of("type", "integer", "minimum", 1, "exclusiveMaximum", 9, "multipleOf", 2));
        assertThat(props.get("k")).isEqualTo(java.util.Map.of("const", 7));
        assertThat(props.get("arr")).isEqualTo(java.util.Map.of("type", "array", "items", java.util.Map.of("type", "string"),
                "uniqueItems", true, "minItems", 1, "maxItems", 3));
        assertThat(props.get("m")).isEqualTo(java.util.Map.of("type", "object", "additionalProperties", java.util.Map.of("type", "integer"),
                "minProperties", 1, "maxProperties", 2));
        assertThat(props.get("c")).isEqualTo(java.util.Map.of("oneOf", java.util.List.of(java.util.Map.of("type", "string"), java.util.Map.of("type", "integer"))));
        assertThat(props.get("d")).containsKey("anyOf");
        assertThat(props.get("e")).containsKey("allOf");
    }

    @Test
    @SuppressWarnings("unchecked")
    void dropsValuesOutsideTheSubsetInsteadOfHardeningTheContract() {
        var schema = schemaOf("""
                type: object
                properties:
                  t: {type: 5}
                  l: {type: [string, bogus]}
                  e: {type: string, enum: []}
                  r: {type: string, pattern: 5}
                  mn: {type: string, minLength: -1}
                  mf: {type: string, minLength: 1.5}
                  it: {type: array, items: [{type: string}]}
                  ap: {type: object, additionalProperties: "x"}
                  oo: {oneOf: []}
                  co: {const: {a: 1}}
                  req: {type: object, required: "x"}
                  num: {type: number, minimum: "x"}
                  un: {type: boolean, uniqueItems: "yes"}
                  ti: {type: string, title: 5}
                  nt: {not: {type: string}}
                  fa: false
                """);

        var props = (java.util.Map<String, java.util.Map<String, Object>>) schema.get("properties");
        assertThat(props.get("t")).isEmpty();
        assertThat(props.get("l")).isEmpty();
        assertThat(props.get("e")).containsOnlyKeys("type");
        assertThat(props.get("r")).containsOnlyKeys("type");
        assertThat(props.get("mn")).containsOnlyKeys("type");
        assertThat(props.get("mf")).containsOnlyKeys("type");
        assertThat(props.get("it")).containsOnlyKeys("type");
        assertThat(props.get("ap")).containsOnlyKeys("type");
        assertThat(props.get("oo")).isEmpty();
        assertThat(props.get("co")).isEmpty();
        assertThat(props.get("req")).containsOnlyKeys("type");
        assertThat(props.get("num")).containsOnlyKeys("type");
        assertThat(props.get("un")).containsOnlyKeys("type");
        assertThat(props.get("ti")).containsOnlyKeys("type");
        assertThat(props.get("nt")).isEmpty();
        assertThat(props.get("fa")).isEmpty();
        assertThat(read(doc("type: object\nproperties:\n  nt: {not: {type: string}}\n")).warnings())
                .anyMatch(w -> w.contains("keyword not"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void nullableAndExclusiveBounds() {
        var schema = schemaOf("""
                type: object
                properties:
                  a: {type: string, nullable: true, enum: [x]}
                  b: {type: [string], nullable: true}
                  c: {type: integer, minimum: 3, exclusiveMinimum: true, maximum: 5, exclusiveMaximum: false}
                  d: {type: integer, exclusiveMinimum: true}
                  e: {nullable: true}
                """);
        var props = (java.util.Map<String, java.util.Map<String, Object>>) schema.get("properties");

        assertThat(props.get("a").get("type")).isEqualTo(java.util.List.of("string", "null"));
        assertThat((java.util.List<Object>) props.get("a").get("enum")).containsExactly("x", null);
        assertThat(props.get("b").get("type")).isEqualTo(java.util.List.of("string", "null"));
        assertThat(props.get("c")).isEqualTo(java.util.Map.of("type", "integer", "exclusiveMinimum", 3, "maximum", 5));
        assertThat(props.get("d")).containsOnlyKeys("type");
        assertThat(props.get("e")).isEmpty();
    }

    @Test
    void doesNotAcceptNullableInOpenApi31() {
        String yaml = "openapi: 3.1.0\npaths:\n  /a:\n    get:\n      operationId: a\n      responses:\n        '200':\n"
                + "          content:\n            application/json:\n              schema: {type: string, nullable: true, exclusiveMinimum: 2}\n";

        assertThat(read(yaml).draft().operations().get(0).responses().get("200").schema())
                .isEqualTo(java.util.Map.of("type", "string", "exclusiveMinimum", 2));
    }

    @Test
    void cleansAndBoundsTexts() {
        var schema = schemaOf("type: string\ndescription: \"" + "x".repeat(600) + "\\u0001y\"\n");

        assertThat((String) schema.get("description")).hasSize(500);
        var ctrl = schemaOf("type: string\ndescription: \"a\\u0001b\"\n");
        assertThat(ctrl).containsEntry("description", "ab");
    }

    @Test
    void resolvesParametersBodiesAndResponsesFromComponents() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /items/{id}:
                    parameters:
                      - {name: id, in: path, required: true, schema: {type: string}}
                      - {name: limit, in: query, schema: {type: integer}}
                      - $ref: '#/components/parameters/Trace'
                    put:
                      operationId: put-item
                      description: "Première ligne\\nseconde"
                      parameters:
                        - {name: limit, in: query, required: true, schema: {type: integer, maximum: 10}}
                        - {name: X-Req, in: header, required: true, schema: {type: string}}
                        - {name: nolimit, in: query}
                      requestBody: {$ref: '#/components/requestBodies/Body'}
                      responses:
                        "200": {$ref: '#/components/responses/Ok'}
                        "404": {description: none}
                components:
                  parameters:
                    Trace: {name: X-Trace, in: header, schema: {type: string}}
                  requestBodies:
                    Body:
                      required: true
                      content:
                        application/json; charset=utf-8:
                          schema: {type: object}
                  responses:
                    Ok:
                      content:
                        application/json: {schema: {type: string}}
                """;

        OpenApiImportResult result = read(yaml);
        ConnectorOperation op = result.draft().operations().get(0);

        assertThat(op.operationId()).isEqualTo("put_item");
        assertThat(op.method()).isEqualTo("PUT");
        assertThat(op.summary()).isEqualTo("Première ligne");
        assertThat(op.pathParams()).isEqualTo(java.util.Map.of("type", "object",
                "properties", java.util.Map.of("id", java.util.Map.of("type", "string")), "required", java.util.List.of("id")));
        assertThat(op.query().get("required")).isEqualTo(java.util.List.of("limit"));
        @SuppressWarnings("unchecked")
        var queryProps = (java.util.Map<String, Object>) op.query().get("properties");
        assertThat(queryProps).containsOnlyKeys("limit", "nolimit");
        assertThat(queryProps.get("limit")).isEqualTo(java.util.Map.of("type", "integer", "maximum", 10));
        assertThat(op.headers().get("required")).isEqualTo(java.util.List.of("X-Req"));
        assertThat(op.requestBody().required()).isTrue();
        assertThat(op.requestBody().schema()).isEqualTo(java.util.Map.of("type", "object"));
        assertThat(op.responses().get("200").schema()).isEqualTo(java.util.Map.of("type", "string"));
        assertThat(op.responses().get("404")).isNull();
        assertThat(result.warnings()).anyMatch(w -> w.contains("without a schema")).anyMatch(w -> w.contains("renamed put_item"));
    }

    @Test
    void ignoresNonJsonResponsesAndUnsupportedMethods() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /a:
                    head: {operationId: h, responses: {"200": {description: x}}}
                    options: {operationId: o, responses: {"200": {description: x}}}
                    get:
                      operationId: a
                      responses:
                        "200": {content: {text/plain: {schema: {type: string}}}}
                        "abc": {description: bad}
                        default: {description: other}
                """;

        OpenApiImportResult result = read(yaml);

        assertThat(result.draft().operations()).hasSize(1);
        assertThat(result.draft().operations().get(0).responses()).containsOnlyKeys("200", "default");
        assertThat(result.draft().operations().get(0).responses().get("200")).isNull();
        assertThat(result.warnings()).anyMatch(w -> w.contains("HEAD")).anyMatch(w -> w.contains("OPTIONS"))
                .anyMatch(w -> w.contains("abc"));
    }

    @Test
    void refusesPathItemRefsAndUnknownLocalReferences() {
        assertThatThrownBy(() -> read("openapi: 3.0.0\npaths:\n  /a: {$ref: '#/x'}\n")).hasMessageContaining("path item");
        assertThatThrownBy(() -> read(doc("$ref: '#/components/schemas/Missing'")))
                .hasMessageContaining("does not define");
        assertThatThrownBy(() -> read("openapi: 3.0.0\npaths:\n  /a:\n    get:\n      parameters: [{$ref: '#/components/parameters/Nope'}]\n"
                + "      responses: {'200': {description: x}}\n")).hasMessageContaining("does not define");
        assertThatThrownBy(() -> read("openapi: 3.0.0\npaths:\n  /a:\n    get:\n      parameters: [{$ref: 'http://x/y'}]\n"
                + "      responses: {'200': {description: x}}\n")).hasMessageContaining("only local");
        assertThatThrownBy(() -> read("openapi: 3.0.0\npaths:\n  /a:\n    get:\n      requestBody: {$ref: '#/components/requestBodies/A/B'}\n"
                + "      responses: {'200': {description: x}}\n")).hasMessageContaining("only local");
    }

    @Test
    void namesAreSanitizedAndCollisionsDoNotMixSchemas() {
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
                              schema:
                                type: object
                                properties:
                                  p: {$ref: '#/components/schemas/My Pet'}
                                  q: {$ref: '#/components/schemas/My_Pet'}
                                  r: {$ref: '#/components/schemas/1st'}
                components:
                  schemas:
                    "My Pet": {type: string}
                    My_Pet: {type: integer}
                    1st: {type: boolean}
                """;

        OpenApiImportResult result = read(yaml);

        assertThat(result.draft().schemas()).containsOnlyKeys("My_Pet", "S1st");
        assertThat(result.draft().schemas().get("My_Pet")).isEqualTo(java.util.Map.of("type", "string"));
        assertThat(result.warnings()).anyMatch(w -> w.contains("two schemas map to the name"));
    }

    @Test
    void doesNotAcceptEmptyOrNonObjectDocuments() {
        assertThatThrownBy(() -> read("- a\n- b\n")).hasMessageContaining("object");
        assertThatThrownBy(() -> read("{\"openapi\": \"3.0.0\", \"paths\": {\"/a\": 1}")).isInstanceOf(ConnectorValidationException.class);
        assertThat(read("openapi: 3.0.0\n").draft().operations()).isEmpty();
        assertThat(read("{\"openapi\":\"3.0.0\",\"paths\":{}}").skipped()).isEmpty();
        assertThat(read("\uFEFF{\"openapi\":\"3.0.0\"}").ignoredServers()).isZero();
        assertThat(read("{\"openapi\":\"3.0.0\",\"servers\":[{},{}]}").ignoredServers()).isEqualTo(2);
    }

    @Test
    void acceptsExactlyTwoHundredOperationsAndRefusesOneMore() {
        assertThat(read(operations(ContractRules.MAX_OPERATIONS)).draft().operations()).hasSize(ContractRules.MAX_OPERATIONS);
        assertThatThrownBy(() -> read(operations(ContractRules.MAX_OPERATIONS + 1)))
                .isInstanceOf(ConnectorValidationException.class)
                .hasMessage("openapi: " + (ContractRules.MAX_OPERATIONS + 1)
                        + " operations; at most " + ContractRules.MAX_OPERATIONS
                        + " per contract (filter by tag or operationId)");

        StringBuilder filtered = new StringBuilder("openapi: 3.0.0\npaths:\n");
        for (int i = 0; i < ContractRules.MAX_OPERATIONS; i++) {
            filtered.append(operationPath(i, "keep"));
        }
        filtered.append(operationPath(ContractRules.MAX_OPERATIONS, "other"));
        assertThat(read(filtered.toString(), "keep", Set.of()).draft().operations()).hasSize(ContractRules.MAX_OPERATIONS);
        assertThatThrownBy(() -> read(filtered.toString()))
                .isInstanceOf(ConnectorValidationException.class)
                .hasMessageContaining((ContractRules.MAX_OPERATIONS + 1) + " operations");
    }

    @Test
    void blankTagAndNullOperationIdsKeepEveryOperation() {
        byte[] doc = operations(1).getBytes(StandardCharsets.UTF_8);

        assertThat(reader.read(doc, "  ", null).draft().operations()).extracting(ConnectorOperation::operationId)
                .containsExactly("op0");
        assertThat(reader.read(doc, null, null).draft().operations()).hasSize(1);
    }

    @Test
    void filtersOperationIdOnlyWhenItIsTheStringThatWasAskedFor() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /a:
                    get:
                      operationId: keepMe
                      tags: [keep]
                      responses: {"200": {description: x}}
                    post:
                      operationId: 5
                      tags: [keep]
                      responses: {"200": {description: x}}
                    put:
                      tags: [keep]
                      responses: {"200": {description: x}}
                  /b:
                    get:
                      operationId: keepMe
                      tags: [drop]
                      responses: {"200": {description: x}}
                    delete:
                      operationId: other
                      tags: [keep]
                      responses: {"200": {description: x}}
                """;

        assertThat(read(yaml, "keep", Set.of("keepMe")).draft().operations())
                .extracting(ConnectorOperation::operationId).containsExactly("keepMe");
        assertThat(read(yaml, "keep", Set.of()).draft().operations())
                .extracting(ConnectorOperation::operationId).containsExactly("keepMe", "post__a", "put__a", "other");
        assertThat(read(yaml, null, Set.of("keepMe")).draft().operations())
                .extracting(ConnectorOperation::pathTemplate).containsExactly("/a", "/b");
    }

    @Test
    void assignsDistinctIdsWhenThreeOperationIdsSanitizeToTheSameName() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /a:
                    get:
                      operationId: "a b"
                      responses: {"200": {description: x}}
                  /b:
                    get:
                      operationId: a_b
                      responses: {"200": {description: x}}
                  /c:
                    get:
                      operationId: "a.b"
                      responses: {"200": {description: x}}
                """;

        assertThat(read(yaml).draft().operations()).extracting(ConnectorOperation::operationId)
                .containsExactly("a_b", "a_b_2", "a_b_3");
    }

    @Test
    void prefixesANonLetterOperationIdAndTruncatesAtFiftySixCharacters() {
        String fiftySix = "b".repeat(56);
        String fiftySeven = "a".repeat(57);
        String yaml = """
                openapi: 3.0.0
                paths:
                  /n:
                    get:
                      operationId: "1go"
                      responses: {"200": {description: x}}
                  /s:
                    get:
                      operationId: %s
                      responses: {"200": {description: x}}
                  /t:
                    get:
                      operationId: %s
                      responses: {"200": {description: x}}
                """.formatted(fiftySix, fiftySeven);

        OpenApiImportResult result = read(yaml);

        assertThat(result.draft().operations()).extracting(ConnectorOperation::operationId)
                .containsExactly("op_1go", fiftySix, "a".repeat(56));
        assertThat(result.warnings()).anyMatch(w -> w.contains("renamed op_1go"))
                .anyMatch(w -> w.contains("renamed " + "a".repeat(56)))
                .noneMatch(w -> w.contains("renamed " + fiftySix));
    }

    @Test
    void keepsAnEmptyOperationObjectAndIgnoresTrace() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /a:
                    get: {}
                    trace: {operationId: hidden, responses: {"200": {description: x}}}
                """;

        OpenApiImportResult result = read(yaml);

        assertThat(result.draft().operations()).singleElement().satisfies(op -> {
            assertThat(op.operationId()).isEqualTo("get__a");
            assertThat(op.responses()).isEmpty();
            assertThat(op.pathParams()).isNull();
        });
        assertThat(result.warnings()).anyMatch(w -> w.contains("TRACE"));
    }

    @Test
    void pathParametersStayRequiredAndASchemaLessParameterIsTheOnlyOneWarned() {
        String withSchema = """
                openapi: 3.0.0
                paths:
                  /items/{id}:
                    get:
                      operationId: get
                      parameters:
                        - {name: id, in: path, required: false, schema: {type: string, minLength: 1}}
                        - {name: q, in: query, required: false, schema: {type: integer}}
                      responses: {"200": {description: x}}
                """;
        String withoutSchema = """
                openapi: 3.0.0
                paths:
                  /a:
                    get:
                      operationId: a
                      parameters: [{name: q, in: query, required: true}]
                      responses: {"200": {description: x}}
                """;

        ConnectorOperation with = read(withSchema).draft().operations().get(0);
        assertThat(with.pathParams().get("required")).isEqualTo(List.of("id"));
        assertThat(with.query()).doesNotContainKey("required");
        assertThat(read(withSchema).warnings()).noneMatch(w -> w.contains("without a schema"));

        OpenApiImportResult bare = read(withoutSchema);
        assertThat(bare.warnings()).anyMatch(w -> w.equals("a query parameter without a schema is not constrained"));
        @SuppressWarnings("unchecked")
        var props = (Map<String, Map<String, Object>>) bare.draft().operations().get(0).query().get("properties");
        assertThat(props.get("q")).isEmpty();
    }

    @Test
    void dropsPlatformHeadersAndKeepsTheCallerHeader() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /a:
                    post:
                      operationId: a
                      parameters:
                        - {name: proxy-secret, in: header, required: true, schema: {type: string}}
                        - {name: Content-Type, in: header, schema: {type: string}}
                        - {name: X-Trace, in: header, required: true, schema: {type: string, minLength: 2}}
                      responses: {"200": {description: x}}
                """;

        ConnectorOperation op = read(yaml).draft().operations().get(0);

        assertThat(op.headers().get("required")).isEqualTo(List.of("X-Trace"));
        @SuppressWarnings("unchecked")
        var props = (Map<String, Object>) op.headers().get("properties");
        assertThat(props).containsOnlyKeys("X-Trace");
        assertThat(read(yaml).warnings()).anyMatch(w -> w.contains("header proxy-secret"))
                .anyMatch(w -> w.contains("header Content-Type"));
    }

    @Test
    void requestBodyWithoutSchemaIsAnEmptyObjectAndResponseWithoutSchemaHasNone() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /a:
                    post:
                      operationId: a
                      requestBody:
                        required: false
                        content:
                          Application/JSON: {}
                      responses:
                        "100":
                          content:
                            application/json: {}
                        "599": {description: last}
                        "099": {description: low}
                        "600": {description: high}
                        "2XX": {description: range}
                        default:
                          content:
                            application/json:
                              schema: {type: string, minLength: 1}
                """;

        ConnectorOperation op = read(yaml).draft().operations().get(0);

        assertThat(op.requestBody().required()).isFalse();
        assertThat(op.requestBody().contentType()).isEqualTo("application/json");
        assertThat(op.requestBody().schema()).isEmpty();
        assertThat(op.responses().get("100").schema()).isNull();
        assertThat(op.responses().get("599")).isNull();
        assertThat(op.responses().get("default").schema()).containsEntry("minLength", 1);
        assertThat(op.responses()).containsOnlyKeys("100", "599", "default");
        assertThat(read(yaml).warnings()).anyMatch(w -> w.contains("099")).anyMatch(w -> w.contains("600"));
    }

    @Test
    void skipsABodyThatIsOnlyJsonPatch() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /a:
                    post:
                      operationId: a
                      requestBody:
                        content:
                          application/json-patch+json:
                            schema: {type: array}
                      responses: {"200": {description: x}}
                  /b:
                    get:
                      operationId: b
                      responses: {"200": {description: x}}
                """;

        OpenApiImportResult result = read(yaml);

        assertThat(result.draft().operations()).extracting(ConnectorOperation::operationId).containsExactly("b");
        assertThat(result.skipped()).singleElement().satisfies(s -> assertThat(s.reason()).isEqualTo("request body is not application/json"));
    }

    @Test
    void summaryWinsOverDescriptionAndStopsAtTwoHundredCharacters() {
        String exact = "s".repeat(200);
        String longer = "s".repeat(201);
        String yaml = """
                openapi: 3.0.0
                paths:
                  /exact:
                    get:
                      operationId: exact
                      summary: "%s"
                      description: "ignored"
                      responses: {"200": {description: x}}
                  /long:
                    get:
                      operationId: longOne
                      summary: "%s"
                      responses: {"200": {description: x}}
                  /desc:
                    get:
                      operationId: desc
                      description: "%s\\nsecond"
                      responses: {"200": {description: x}}
                """.formatted(exact, longer, longer);

        List<ConnectorOperation> ops = read(yaml).draft().operations();

        assertThat(ops).extracting(ConnectorOperation::summary).containsExactly(exact, "s".repeat(200), "s".repeat(200));
    }

    @Test
    void refusesUnsupportedOpenApiVersionsWithTheExactMessage() {
        for (String version : List.of("3.0", "3.1", "3.2.0", "2.0", "4.0.0")) {
            assertThatThrownBy(() -> read("openapi: \"" + version + "\"\npaths: {}\n"))
                    .as(version)
                    .isInstanceOf(ConnectorValidationException.class)
                    .hasMessage("openapi: only OpenAPI 3.0.x and 3.1.x documents are supported");
        }
        assertThatThrownBy(() -> read("paths: {}\n"))
                .hasMessage("openapi: only OpenAPI 3.0.x and 3.1.x documents are supported");
    }

    @Test
    void refusesExternalReferencesWithoutContactingTheNetworkOrTheFilesystem() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(200);
            String remote = "http://127.0.0.1:" + server.getLocalPort() + "/pet.json";
            assertThatThrownBy(() -> read(schemaRef(remote)))
                    .isInstanceOf(ConnectorValidationException.class)
                    .hasMessage("openapi: only local references to #/components/schemas/Name are followed");
            assertThatThrownBy(() -> read(schemaRef("file:///etc/passwd")))
                    .isInstanceOf(ConnectorValidationException.class)
                    .hasMessage("openapi: only local references to #/components/schemas/Name are followed");
            assertThatThrownBy(() -> read("openapi: 3.0.0\npaths:\n  /a:\n    get:\n      parameters: [{$ref: '" + remote + "'}]\n"
                    + "      responses: {'200': {description: x}}\n"))
                    .isInstanceOf(ConnectorValidationException.class)
                    .hasMessage("openapi: only local references to #/components/parameters/Name are followed");
            assertThatThrownBy(server::accept).isInstanceOf(SocketTimeoutException.class);
        }
    }

    @Test
    void followsNineLocalReferencesAndRefusesTheTenth() {
        OpenApiImportResult accepted = read(parameterChain(9));
        @SuppressWarnings("unchecked")
        var props = (Map<String, Map<String, Object>>) accepted.draft().operations().get(0).query().get("properties");
        assertThat(props.get("q")).isEqualTo(Map.of("type", "string", "minLength", 1));

        assertThatThrownBy(() -> read(parameterChain(10)))
                .isInstanceOf(ConnectorValidationException.class)
                .hasMessage("openapi: $ref chain too long");
    }

    @Test
    void cutsACycleBetweenTwoSchemas() {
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
                              schema: {$ref: '#/components/schemas/A'}
                components:
                  schemas:
                    A:
                      type: object
                      properties:
                        b: {$ref: '#/components/schemas/B'}
                    B:
                      type: object
                      properties:
                        a: {$ref: '#/components/schemas/A'}
                """;

        OpenApiImportResult result = read(yaml);
        @SuppressWarnings("unchecked")
        var aProps = (Map<String, Object>) result.draft().schemas().get("A").get("properties");
        @SuppressWarnings("unchecked")
        var bProps = (Map<String, Object>) result.draft().schemas().get("B").get("properties");

        assertThat(aProps.get("b")).isEqualTo(Map.of("$ref", "#/schemas/B"));
        assertThat(bProps.get("a")).isEqualTo(Map.of());
        assertThat(result.warnings()).anyMatch(w -> w.contains("cyclic reference through schema A"));
    }

    @Test
    void nullableReferenceBecomesOneOfAndAPlainReferenceStaysAReference() {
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
                              schema:
                                type: object
                                properties:
                                  plain: {$ref: '#/components/schemas/Name'}
                                  optional: {nullable: true, $ref: '#/components/schemas/Name'}
                components:
                  schemas:
                    Name: {type: string, minLength: 1}
                """;

        @SuppressWarnings("unchecked")
        var props = (Map<String, Object>) read(yaml).draft().operations().get(0).responses().get("200").schema().get("properties");

        assertThat(props.get("plain")).isEqualTo(Map.of("$ref", "#/schemas/Name"));
        assertThat(props.get("optional")).isEqualTo(Map.of("oneOf", List.of(
                Map.of("$ref", "#/schemas/Name"), Map.of("type", "null"))));
        assertThat(read(yaml).draft().schemas().get("Name")).isEqualTo(Map.of("type", "string", "minLength", 1));
    }

    @Test
    void keepsASchemaNestedThirteenLevelsAndTruncatesTheFourteenth() {
        OpenApiImportResult kept = read(doc(nestProps("{type: string, minLength: 2}", 13)));
        assertThat(kept.warnings()).noneMatch(w -> w.contains("truncated"));
        assertThat(leaf(schemaOf(kept), "properties", "p", 13)).containsEntry("type", "string").containsEntry("minLength", 2);

        OpenApiImportResult cut = read(doc(nestProps("{type: string, minLength: 2}", 14)));
        assertThat(cut.warnings()).anyMatch(w -> w.contains("a schema nested more than 14 levels was truncated"));
        assertThat(leaf(schemaOf(cut), "properties", "p", 14)).isEmpty();
    }

    @Test
    void descendingIntoItemsAdditionalPropertiesOrCombinatorsCountsTowardTheDepthLimit() {
        assertThat(read(doc(nest("{type: array, items: ", "{type: string, minLength: 3}", "}", 13))).warnings())
                .noneMatch(w -> w.contains("truncated"));
        OpenApiImportResult items = read(doc(nest("{type: array, items: ", "{type: string, minLength: 3}", "}", 14)));
        assertThat(items.warnings()).anyMatch(w -> w.contains("truncated"));
        assertThat(leaf(schemaOf(items), "items", null, 14)).isEmpty();

        OpenApiImportResult extra = read(doc(nest("{type: object, additionalProperties: ", "{type: integer, minimum: 1}", "}", 14)));
        assertThat(extra.warnings()).anyMatch(w -> w.contains("truncated"));
        assertThat(leaf(schemaOf(extra), "additionalProperties", null, 14)).isEmpty();

        String deepOne = "{oneOf: [" + nest("{type: array, items: ", "{type: string}", "}", 13) + "]}";
        assertThat(read(doc(deepOne)).warnings()).anyMatch(w -> w.contains("truncated"));
    }

    @Test
    void keepsBoundsAtTheirLimitAndDropsTheNextValue() {
        assertThat(schemaOf("type: string\nminLength: 0\nmaxLength: 0\n")).containsEntry("minLength", 0).containsEntry("maxLength", 0);

        Map<String, Object> enumAtLimit = schemaOf(enumSchema(ContractRules.MAX_ENUM, false));
        assertThat((List<?>) enumAtLimit.get("enum")).hasSize(ContractRules.MAX_ENUM);
        OpenApiImportResult enumOver = read(doc(enumSchema(ContractRules.MAX_ENUM + 1, false)));
        assertThat(enumOver.draft().operations().get(0).responses().get("200").schema()).containsOnlyKeys("type");
        assertThat(enumOver.warnings()).anyMatch(w -> w.contains("an enum outside the supported subset"));

        Map<String, Object> nullableFull = schemaOf(enumSchema(ContractRules.MAX_ENUM, true));
        assertThat((List<?>) nullableFull.get("enum")).hasSize(ContractRules.MAX_ENUM).doesNotContainNull();
        List<?> nullableEnum = (List<?>) schemaOf(enumSchema(ContractRules.MAX_ENUM - 1, true)).get("enum");
        assertThat(nullableEnum).hasSize(ContractRules.MAX_ENUM);
        assertThat(nullableEnum.get(nullableEnum.size() - 1)).isNull();

        assertThat((List<?>) schemaOf(requiredSchema(ContractRules.MAX_PROPERTIES)).get("required")).hasSize(ContractRules.MAX_PROPERTIES);
        OpenApiImportResult requiredOver = read(doc(requiredSchema(ContractRules.MAX_PROPERTIES + 1)));
        assertThat(requiredOver.draft().operations().get(0).responses().get("200").schema()).containsOnlyKeys("type");
        assertThat(requiredOver.warnings()).anyMatch(w -> w.contains("a required list outside the supported subset"));

        assertThat((List<?>) schemaOf(combinatorSchema(ContractRules.MAX_COMBINATOR)).get("oneOf")).hasSize(ContractRules.MAX_COMBINATOR);
        OpenApiImportResult combinatorOver = read(doc(combinatorSchema(ContractRules.MAX_COMBINATOR + 1)));
        assertThat(combinatorOver.draft().operations().get(0).responses().get("200").schema()).isEmpty();
        assertThat(combinatorOver.warnings()).anyMatch(w -> w.contains("oneOf outside the supported subset"));

        String twoFiftySix = "c".repeat(256);
        assertThat(schemaOf("type: string\nconst: \"" + twoFiftySix + "\"\n")).containsEntry("const", twoFiftySix);
        OpenApiImportResult constOver = read(doc("type: string\nconst: \"" + "c".repeat(257) + "\"\n"));
        assertThat(constOver.draft().operations().get(0).responses().get("200").schema()).containsOnlyKeys("type");
        assertThat(constOver.warnings()).anyMatch(w -> w.contains("a const outside the supported subset"));

        String text = "d".repeat(ContractRules.MAX_TEXT);
        assertThat(schemaOf("type: string\ndescription: \"" + text + "\"\n")).containsEntry("description", text);
        assertThat(schemaOf("type: string\ndescription: \"" + text + "x\"\n")).containsEntry("description", text);
    }

    @Test
    void describesAtMostTwoHundredPropertiesAndDropsANameOfOneHundredTwentyNineCharacters() {
        OpenApiImportResult atLimit = read(doc(propertiesSchema(ContractRules.MAX_PROPERTIES)));
        @SuppressWarnings("unchecked")
        var kept = (Map<String, Object>) atLimit.draft().operations().get(0).responses().get("200").schema().get("properties");
        assertThat(kept).hasSize(ContractRules.MAX_PROPERTIES).containsKey("p0").containsKey("p" + (ContractRules.MAX_PROPERTIES - 1));
        assertThat(atLimit.warnings()).noneMatch(w -> w.contains("more than"));

        OpenApiImportResult over = read(doc(propertiesSchema(ContractRules.MAX_PROPERTIES + 1)));
        @SuppressWarnings("unchecked")
        var trimmed = (Map<String, Object>) over.draft().operations().get(0).responses().get("200").schema().get("properties");
        assertThat(trimmed).hasSize(ContractRules.MAX_PROPERTIES).doesNotContainKey("p" + ContractRules.MAX_PROPERTIES);
        assertThat(over.warnings()).anyMatch(w -> w.contains("more than " + ContractRules.MAX_PROPERTIES + " properties"));

        String name128 = "n".repeat(128);
        String name129 = "m".repeat(129);
        String yaml = "type: object\nproperties:\n  " + name128 + ": {type: string, minLength: 1}\n  " + name129 + ": {type: integer}\n";
        OpenApiImportResult names = read(doc(yaml));
        @SuppressWarnings("unchecked")
        var props = (Map<String, Object>) names.draft().operations().get(0).responses().get("200").schema().get("properties");
        assertThat(props).containsOnlyKeys(name128);
        assertThat(names.warnings()).anyMatch(w -> w.contains("longer than 128 characters"));
    }

    @Test
    void listsAtMostOneHundredWarningsAndDoesNotCountARepeatedOne() {
        OpenApiImportResult quiet = read(operations(1));
        assertThat(quiet.warnings()).noneMatch(w -> w.contains("more warning"));

        OpenApiImportResult overflow = read(doc(keywordSchema(101)));
        assertThat(overflow.warnings()).hasSize(101);
        assertThat(overflow.warnings()).filteredOn(w -> w.startsWith("keyword k")).hasSize(100);
        assertThat(overflow.warnings()).doesNotContain("keyword k100 is not supported; its constraint is not enforced");
        assertThat(overflow.warnings()).contains("… 1 more warning(s) not listed");

        StringBuilder schema = new StringBuilder("type: object\n");
        for (int i = 0; i < 99; i++) {
            schema.append("k").append(i).append(": 1\n");
        }
        schema.append("properties:\n  a: {type: 1}\n  b: {type: 2}\n");
        OpenApiImportResult repeated = read(doc(schema.toString()));
        assertThat(repeated.warnings()).hasSize(100).doesNotContain("… 1 more warning(s) not listed");
        assertThat(repeated.warnings()).contains("an unknown schema type was ignored");
    }

    @Test
    void warnsWithTheExactTextWhenASchemaValueIsOutsideTheSubset() {
        String yaml = """
                type: object
                properties:
                  f: false
                  t: true
                  badType: {type: 5}
                  badConst: {const: {a: 1}}
                  badItems: {type: array, items: [{type: string}]}
                  id: {type: string, readOnly: true}
                  secret: {type: string, writeOnly: true}
                  reason: {type: string}
                required: [id, secret, reason]
                """;

        OpenApiImportResult result = read(doc(yaml));
        @SuppressWarnings("unchecked")
        var props = (Map<String, Object>) result.draft().operations().get(0).responses().get("200").schema().get("properties");

        assertThat(props.get("f")).isEqualTo(Map.of());
        assertThat(props.get("t")).isEqualTo(Map.of());
        assertThat(result.draft().schemas()).isEmpty();
        assertThat(result.draft().operations().get(0).responses().get("200").schema().get("required")).isEqualTo(List.of("reason"));
        assertThat(result.warnings())
                .contains("an unknown schema type was ignored")
                .contains("a const outside the supported subset is not enforced")
                .contains("items must be a single schema; ignored")
                .contains("readOnly/writeOnly properties are not required (they apply to one direction only)");
        assertThat(read(doc("properties:\n  f: false\n")).warnings())
                .contains("a schema \"false\" was replaced by an unconstrained schema");
        assertThat(read(doc("properties:\n  t: true\n")).warnings())
                .noneMatch(w -> w.contains("replaced by an unconstrained schema"));
    }

    @Test
    void keepsATimestampAsText() {
        String yaml = """
                openapi: 3.0.0
                paths:
                  /a:
                    get:
                      operationId: a
                      summary: 2020-01-02
                      responses:
                        "200":
                          content:
                            application/json:
                              schema: {const: 2020-01-02T03:04:05Z}
                """;

        OpenApiImportResult result = read(yaml);

        assertThat(result.draft().operations().get(0).summary()).isEqualTo("2020-01-02");
        assertThat(result.draft().operations().get(0).responses().get("200").schema())
                .containsEntry("const", "2020-01-02T03:04:05Z");
    }

    @Test
    void refusesAnEmptyRefNameEvenWhenThatEntryExists() {
        String schema = """
                openapi: 3.0.0
                paths:
                  /a:
                    get:
                      operationId: a
                      responses:
                        "200":
                          content:
                            application/json:
                              schema: {$ref: '#/components/schemas/'}
                components:
                  schemas:
                    "": {type: string}
                """;
        String parameter = """
                openapi: 3.0.0
                paths:
                  /a:
                    get:
                      operationId: a
                      parameters: [{$ref: '#/components/parameters/'}]
                      responses: {"200": {description: x}}
                components:
                  parameters:
                    "": {name: q, in: query, schema: {type: string}}
                """;
        String body = """
                openapi: 3.0.0
                paths:
                  /a:
                    post:
                      operationId: a
                      requestBody: {$ref: '#/components/requestBodies/'}
                      responses: {"200": {description: x}}
                components:
                  requestBodies:
                    "": {content: {application/json: {schema: {type: string}}}}
                """;
        String response = """
                openapi: 3.0.0
                paths:
                  /a:
                    get:
                      operationId: a
                      responses:
                        "200": {$ref: '#/components/responses/'}
                components:
                  responses:
                    "": {description: ok, content: {application/json: {schema: {type: string}}}}
                """;

        assertThatThrownBy(() -> read(schema)).isInstanceOf(ConnectorValidationException.class)
                .hasMessage("openapi: only local references to #/components/schemas/Name are followed");
        assertThatThrownBy(() -> read(parameter)).isInstanceOf(ConnectorValidationException.class)
                .hasMessage("openapi: only local references to #/components/parameters/Name are followed");
        assertThatThrownBy(() -> read(body)).isInstanceOf(ConnectorValidationException.class)
                .hasMessage("openapi: only local references to #/components/requestBodies/Name are followed");
        assertThatThrownBy(() -> read(response)).isInstanceOf(ConnectorValidationException.class)
                .hasMessage("openapi: only local references to #/components/responses/Name are followed");
    }

    @Test
    void refusesAPathItemReferenceWithTheExactMessage() {
        assertThatThrownBy(() -> read("openapi: 3.0.0\npaths:\n  /a: {$ref: '#/components/pathItems/A'}\n"))
                .isInstanceOf(ConnectorValidationException.class)
                .hasMessage("openapi: a path item with $ref is not supported");
    }

    private OpenApiImportResult read(String yaml, String tag, Set<String> operationIds) {
        return reader.read(yaml.getBytes(StandardCharsets.UTF_8), tag, operationIds);
    }

    private static String operations(int count) {
        StringBuilder yaml = new StringBuilder("openapi: 3.0.0\npaths:\n");
        for (int i = 0; i < count; i++) {
            yaml.append(operationPath(i, null));
        }
        return yaml.toString();
    }

    private static String operationPath(int index, String tag) {
        StringBuilder path = new StringBuilder();
        path.append("  /p").append(index).append(":\n    get:\n      operationId: op").append(index).append('\n');
        if (tag != null) {
            path.append("      tags: [").append(tag).append("]\n");
        }
        path.append("      responses:\n        '200': {description: x}\n");
        return path.toString();
    }

    /** {@code links} suivis : 9 tient dans les 10 itérations, 10 est refusé. */
    private static String parameterChain(int links) {
        StringBuilder yaml = new StringBuilder();
        yaml.append("openapi: 3.0.0\npaths:\n  /a:\n    get:\n      operationId: a\n      parameters:\n        - {$ref: '#/components/parameters/P")
                .append(links)
                .append("'}\n      responses:\n        '200': {description: x}\ncomponents:\n  parameters:\n");
        for (int k = links; k >= 2; k--) {
            yaml.append("    P").append(k).append(": {$ref: '#/components/parameters/P").append(k - 1).append("'}\n");
        }
        yaml.append("    P1: {name: q, in: query, schema: {type: string, minLength: 1}}\n");
        return yaml.toString();
    }

    private static String schemaRef(String ref) {
        return "openapi: 3.0.0\npaths:\n  /a:\n    get:\n      operationId: a\n      responses:\n        '200':\n"
                + "          content:\n            application/json:\n              schema: {$ref: '" + ref + "'}\n";
    }

    private static String nestProps(String leaf, int levels) {
        return nest("{type: object, properties: {p: ", leaf, "}}", levels);
    }

    private static String nest(String open, String leaf, String close, int levels) {
        StringBuilder schema = new StringBuilder(leaf);
        for (int i = 0; i < levels; i++) {
            schema.insert(0, open).append(close);
        }
        return schema.toString();
    }

    private static String enumSchema(int size, boolean nullable) {
        StringBuilder schema = new StringBuilder("type: string\n");
        if (nullable) {
            schema.append("nullable: true\n");
        }
        schema.append("enum: [");
        for (int i = 0; i < size; i++) {
            if (i > 0) {
                schema.append(", ");
            }
            schema.append(i);
        }
        schema.append("]\n");
        return schema.toString();
    }

    private static String requiredSchema(int size) {
        StringBuilder schema = new StringBuilder("type: object\nrequired: [");
        for (int i = 0; i < size; i++) {
            if (i > 0) {
                schema.append(", ");
            }
            schema.append('n').append(i);
        }
        schema.append("]\n");
        return schema.toString();
    }

    private static String combinatorSchema(int size) {
        StringBuilder schema = new StringBuilder("oneOf: [");
        for (int i = 0; i < size; i++) {
            if (i > 0) {
                schema.append(", ");
            }
            schema.append("{type: string}");
        }
        schema.append("]\n");
        return schema.toString();
    }

    private static String propertiesSchema(int count) {
        StringBuilder schema = new StringBuilder("type: object\nproperties:\n");
        for (int i = 0; i < count; i++) {
            schema.append("  p").append(i).append(": {type: string}\n");
        }
        return schema.toString();
    }

    private static String keywordSchema(int count) {
        StringBuilder schema = new StringBuilder("type: string\n");
        for (int i = 0; i < count; i++) {
            schema.append("k").append(i).append(": 1\n");
        }
        return schema.toString();
    }

    private static Map<String, Object> schemaOf(OpenApiImportResult result) {
        return result.draft().operations().get(0).responses().get("200").schema();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> leaf(Map<String, Object> schema, String keyword, String property, int levels) {
        Map<String, Object> current = schema;
        for (int i = 0; i < levels; i++) {
            Object next = current.get(keyword);
            if ("properties".equals(keyword) && next instanceof Map<?, ?> properties) {
                next = properties.get(property);
            }
            if (!(next instanceof Map<?, ?> child)) {
                return current;
            }
            current = (Map<String, Object>) child;
        }
        return current;
    }
}


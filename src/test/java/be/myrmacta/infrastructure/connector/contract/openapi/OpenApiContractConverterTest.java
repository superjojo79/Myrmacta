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
}


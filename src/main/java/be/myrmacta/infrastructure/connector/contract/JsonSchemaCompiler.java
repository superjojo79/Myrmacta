package be.myrmacta.infrastructure.connector.contract;

import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.contract.ContractRules;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import com.networknt.schema.resource.SchemaLoader;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Compile les schémas d'un contrat avec networknt (JSON Schema 2020-12). Le registre n'a <b>aucun</b> chargeur de
 * ressource : un {@code $ref} qui sortirait du document n'est jamais résolu, ni par le réseau ni par le disque
 * (TODO §158, D-CONTRACT-NO-FETCH). Les {@code $ref} du contrat ({@code #/schemas/Nom}) sont réécrits en {@code #/$defs/Nom}.
 */
public final class JsonSchemaCompiler {

    private static final String DIALECT = "https://json-schema.org/draft/2020-12/schema";

    private final ObjectMapper mapper;
    private final SchemaRegistry registry;

    public JsonSchemaCompiler(ObjectMapper mapper) {
        this.mapper = mapper;
        this.registry = SchemaRegistry.withDefaultDialect(
                SpecificationVersion.DRAFT_2020_12,
                builder -> builder.schemaLoader(new SchemaLoader(List.of(), List.of())));
    }

    /** Schéma racine {@code schema} avec les schémas nommés du contrat en {@code $defs}. */
    public Schema compile(Map<String, Map<String, Object>> named, Map<String, Object> schema) {
        ObjectNode root = (ObjectNode) mapper.valueToTree(schema);
        rewriteRefs(root);
        ObjectNode defs = root.putObject("$defs");
        named.forEach((name, definition) -> {
            JsonNode copy = mapper.valueToTree(definition);
            rewriteRefs(copy);
            defs.set(name, copy);
        });
        root.put("$schema", DIALECT);
        return registry.getSchema(root.toString());
    }

    /**
     * Vérifie que chaque schéma du contrat se compile <b>et se résout</b> : networknt résout les {@code $ref} à la première
     * validation, d'où une validation à blanc contre {@code null} (le verdict est ignoré, une exception ne l'est pas).
     */
    public void checkAll(ContractDraft draft) {
        try {
            draft.schemas().forEach((name, schema) -> probe(draft.schemas(), schema));
            for (ConnectorOperation op : draft.operations()) {
                for (Map<String, Object> schema : java.util.Arrays.asList(op.pathParams(), op.query(), op.headers())) {
                    if (schema != null) {
                        probe(draft.schemas(), schema);
                    }
                }
                if (op.requestBody() != null && op.requestBody().schema() != null) {
                    probe(draft.schemas(), op.requestBody().schema());
                }
                op.responses().values().stream()
                        .filter(spec -> spec != null && spec.schema() != null)
                        .forEach(spec -> probe(draft.schemas(), spec.schema()));
            }
        } catch (ConnectorValidationException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ConnectorValidationException(
                    "contract: a schema cannot be compiled (" + e.getClass().getSimpleName() + ")");
        }
    }

    private void probe(Map<String, Map<String, Object>> named, Map<String, Object> schema) {
        compile(named, schema).validate(mapper.nullNode());
    }

    private static void rewriteRefs(JsonNode node) {
        if (node instanceof ObjectNode object) {
            JsonNode ref = object.get("$ref");
            if (ref != null && ref.isString() && ref.asString().startsWith(ContractRules.REF_PREFIX)) {
                object.put("$ref", "#/$defs/" + ref.asString().substring(ContractRules.REF_PREFIX.length()));
            }
            object.forEach(JsonSchemaCompiler::rewriteRefs);
        } else if (node instanceof ArrayNode array) {
            array.forEach(JsonSchemaCompiler::rewriteRefs);
        }
    }
}

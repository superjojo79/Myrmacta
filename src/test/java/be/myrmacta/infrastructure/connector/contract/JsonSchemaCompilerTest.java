package be.myrmacta.infrastructure.connector.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import com.networknt.schema.Schema;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** TODO §158 (D-CONTRACT-NO-FETCH, D-CONTRACT-DEPENDENCY). */
class JsonSchemaCompilerTest {

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final JsonSchemaCompiler compiler = new JsonSchemaCompiler(mapper);

    private static ContractDraft draftWith(Map<String, Object> bodySchema) {
        return new ContractDraft(
                Map.of("Id", Map.of("type", "string", "minLength", 2)),
                List.of(new ConnectorOperation("op", "POST", "/x", null, null, null, null,
                        new BodySpec("application/json", bodySchema), Map.of())));
    }

    @Test
    void compiledSchema_validatesAndResolvesNamedSchemas() {
        Schema schema = compiler.compile(
                Map.of("Id", Map.of("type", "string", "minLength", 2)),
                Map.of("type", "object", "properties", Map.of("id", Map.of("$ref", "#/schemas/Id")), "required", List.of("id")));

        assertThat(schema.validate(mapper.readTree("{\"id\":\"ab\"}"))).isEmpty();
        assertThat(schema.validate(mapper.readTree("{\"id\":\"a\"}"))).hasSize(1);
        assertThat(schema.validate(mapper.readTree("{}"))).hasSize(1);
        assertThat(schema.validate(mapper.readTree("{\"id\":5}"))).isNotEmpty();
    }

    @Test
    void checkAll_acceptsAValidContract() {
        assertThatCode(() -> compiler.checkAll(draftWith(
                        Map.of("type", "object", "properties", Map.of("id", Map.of("$ref", "#/schemas/Id"))))))
                .doesNotThrowAnyException();
    }

    @Test
    void remoteAndFileReferences_areNeverFetched() {
        // Le registre n'a aucun chargeur : ces références échouent à la compilation sans toucher au réseau ni au disque.
        for (String ref : List.of("http://127.0.0.1:1/x.json", "https://example.invalid/x.json", "file:///etc/passwd")) {
            long start = System.nanoTime();
            assertThatThrownBy(() -> compiler.checkAll(draftWith(Map.of("$ref", ref))))
                    .as(ref)
                    .isInstanceOf(ConnectorValidationException.class);
            assertThat((System.nanoTime() - start) / 1_000_000).as("no network round trip for " + ref).isLessThan(2_000);
        }
    }

    @Test
    void validationOfAnAbsentRemoteReference_failsInsteadOfFetching() {
        assertThatThrownBy(() -> {
                    Schema schema = compiler.compile(Map.of(), Map.of("$ref", "file:///etc/passwd"));
                    schema.validate(mapper.readTree("{}"));
                })
                .isInstanceOf(RuntimeException.class);
    }
}

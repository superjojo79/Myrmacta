package be.myrmacta.infrastructure.connector.contract;

import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.port.out.JsonSchemaChecker;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Adaptateur du port {@link JsonSchemaChecker} (TODO §158). */
@Component
public class NetworkntJsonSchemaChecker implements JsonSchemaChecker {

    private final JsonSchemaCompiler compiler;

    public NetworkntJsonSchemaChecker(ObjectMapper mapper) {
        this.compiler = new JsonSchemaCompiler(mapper);
    }

    @Override
    public void check(ContractDraft draft) {
        compiler.checkAll(draft);
    }
}

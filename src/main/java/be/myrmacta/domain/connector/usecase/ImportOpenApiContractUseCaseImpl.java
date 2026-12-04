package be.myrmacta.domain.connector.usecase;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.OpenApiImportResult;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.port.in.ImportOpenApiContractUseCase;
import be.myrmacta.domain.connector.port.in.ManageConnectorContractUseCase;
import be.myrmacta.domain.connector.port.out.OpenApiContractReader;
import be.myrmacta.domain.dossier.model.AccessContext;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Import OpenAPI (TODO §158, D-CONTRACT-OPENAPI-SUBSET) : le document est lu une seule fois, ici ; ce qui est stocké est
 * le contrat figé, jamais le document ni une référence vers lui. La pose passe par {@link ManageConnectorContractUseCase}
 * (droits, instance, règles du contrat, journal des révisions).
 */
public final class ImportOpenApiContractUseCaseImpl implements ImportOpenApiContractUseCase {

    private final OpenApiContractReader reader;
    private final ManageConnectorContractUseCase contracts;

    public ImportOpenApiContractUseCaseImpl(OpenApiContractReader reader, ManageConnectorContractUseCase contracts) {
        this.reader = Objects.requireNonNull(reader, "reader");
        this.contracts = Objects.requireNonNull(contracts, "contracts");
    }

    @Override
    public OpenApiImportResult preview(
            UUID instanceId, String tenantId, byte[] document, String tag, Set<String> operationIds, AccessContext.User actor) {
        OpenApiImportResult result = read(document, tag, operationIds);
        if (result.draft().operations().isEmpty()) {
            // Pas de contrat à contrôler, mais les droits et l'instance le sont quand même.
            contracts.history(instanceId, tenantId, actor);
            return result;
        }
        contracts.validate(instanceId, tenantId, result.draft(), actor);
        return result;
    }

    @Override
    public Applied apply(
            UUID instanceId, String tenantId, byte[] document, String tag, Set<String> operationIds, AccessContext.User actor) {
        OpenApiImportResult result = read(document, tag, operationIds);
        if (result.draft().operations().isEmpty()) {
            throw new ConnectorValidationException("openapi: no operation can be imported (see the preview report)");
        }
        ConnectorContract contract = contracts.replace(instanceId, tenantId, result.draft(), actor);
        return new Applied(contract, result);
    }

    private OpenApiImportResult read(byte[] document, String tag, Set<String> operationIds) {
        if (document == null || document.length == 0) {
            throw new ConnectorValidationException("openapi: empty document");
        }
        if (document.length > OpenApiContractReader.MAX_BYTES) {
            throw new ConnectorValidationException("openapi: document exceeds " + OpenApiContractReader.MAX_BYTES + " bytes");
        }
        return reader.read(document, tag, operationIds == null ? Set.of() : operationIds);
    }
}

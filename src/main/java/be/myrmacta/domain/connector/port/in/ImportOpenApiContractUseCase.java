package be.myrmacta.domain.connector.port.in;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.OpenApiImportResult;
import be.myrmacta.domain.dossier.model.AccessContext;
import java.util.Set;
import java.util.UUID;

/** Import d'un document OpenAPI dans le contrat d'une instance {@code http-rest} (TODO §158). */
public interface ImportOpenApiContractUseCase {

    /** Lit et valide sans rien enregistrer. */
    OpenApiImportResult preview(
            UUID instanceId, String tenantId, byte[] document, String tag, Set<String> operationIds, AccessContext.User actor);

    /** Lit, valide, puis pose une nouvelle révision active. */
    Applied apply(
            UUID instanceId, String tenantId, byte[] document, String tag, Set<String> operationIds, AccessContext.User actor);

    record Applied(ConnectorContract contract, OpenApiImportResult result) {}
}

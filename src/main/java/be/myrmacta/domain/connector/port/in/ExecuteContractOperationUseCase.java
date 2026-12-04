package be.myrmacta.domain.connector.port.in;

import be.myrmacta.domain.connector.model.ConnectorCallContext;
import java.util.Map;
import java.util.UUID;

/**
 * Appelle une opération déclarée au contrat d'une instance {@code http-rest} depuis un process (TODO §158,
 * D-CONTRACT-EXECUTION). {@code arguments} ne contient que {@code pathParams}, {@code query}, {@code headers} et {@code body} :
 * la méthode et le chemin viennent du contrat.
 */
public interface ExecuteContractOperationUseCase {

    Map<String, Object> execute(
            UUID instanceId, String tenantId, String operationId, Map<String, Object> arguments, ConnectorCallContext context);
}

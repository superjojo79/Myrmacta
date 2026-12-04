package be.myrmacta.domain.connector.contract;

import java.util.UUID;

public class ConnectorContractNotFoundException extends RuntimeException {

    public ConnectorContractNotFoundException(UUID instanceId) {
        super("No contract for connector instance " + instanceId);
    }

    public ConnectorContractNotFoundException(UUID instanceId, int revision) {
        super("No revision " + revision + " of the contract for connector instance " + instanceId);
    }
}

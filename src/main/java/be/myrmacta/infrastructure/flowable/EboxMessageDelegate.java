package be.myrmacta.infrastructure.flowable;

import be.myrmacta.domain.connector.model.ConnectorCallContext;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.in.ExecuteConnectorUseCase;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.mailroom.model.EboxDossierBinding;
import be.myrmacta.domain.mailroom.model.EboxUnbound;
import be.myrmacta.domain.mailroom.port.out.EboxReadJournal;
import be.myrmacta.domain.workflow.WorkflowVariables;
import be.myrmacta.infrastructure.config.TenantProperties;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;

/**
 * TODO §150, §151 et §165 (D-EBOX-ACTION, D-EBOX-MOVE, D-EBOX-DOSSIER) — socle des briques eBox. Le connecteur
 * ({@code connectorInstanceId}) est un attribut littéral du BPMN, jamais une variable, et doit être de type
 * {@code ebox-inbound}. Le message est celui lié au dossier dans le journal, pas les variables ni les champs
 * {@code eboxRegistre} et {@code eboxMessageId} : un gestionnaire qui les modifie ne peut pas viser un autre message. Une
 * erreur remonte : l'étape échoue et son incident se rejoue.
 */
abstract class EboxMessageDelegate implements JavaDelegate {

    static final String CONNECTOR_TYPE = "ebox-inbound";
    static final String INSTANCE = "connectorInstanceId";

    private final ExecuteConnectorUseCase executeConnector;
    private final ConnectorInstanceRepository instances;
    private final EboxReadJournal journal;
    private final TenantProperties tenantProperties;

    EboxMessageDelegate(ExecuteConnectorUseCase executeConnector, ConnectorInstanceRepository instances, EboxReadJournal journal,
            TenantProperties tenantProperties) {
        this.executeConnector = Objects.requireNonNull(executeConnector, "executeConnector");
        this.instances = Objects.requireNonNull(instances, "instances");
        this.journal = Objects.requireNonNull(journal, "journal");
        this.tenantProperties = Objects.requireNonNull(tenantProperties, "tenantProperties");
    }

    /** Appelle l'opération {@code operation} du connecteur sur le message lié au dossier de l'exécution. */
    final Map<String, Object> call(DelegateExecution execution, String operation, Map<String, Object> extra) {
        String instanceAttribute = DeployedActivityParameters.getLiteral(execution, INSTANCE);
        if (instanceAttribute == null) {
            throw new IllegalArgumentException("connectorInstanceId must be a literal flowable:connectorInstanceId attribute");
        }
        UUID instanceId = UUID.fromString(instanceAttribute);
        String tenantId = tenantProperties.id();
        ConnectorInstanceData instance = instances.findByIdAndTenantId(instanceId, tenantId)
                .orElseThrow(() -> new IllegalStateException("connector instance not found: " + instanceId));
        if (!CONNECTOR_TYPE.equals(instance.connectorType())) {
            throw new IllegalStateException("connector instance " + instanceId + " is not an " + CONNECTOR_TYPE + " instance");
        }
        UUID dossierId = dossierId(execution);
        EboxDossierBinding binding = dossierId == null ? null : journal.bindingOf(tenantId, dossierId).orElse(null);
        if (binding == null) {
            throw new IllegalStateException(EboxUnbound.MESSAGE);
        }
        Map<String, Object> input = new LinkedHashMap<>();
        input.putAll(extra);
        input.put("operation", operation);
        input.put("registry", binding.registryId());
        input.put("messageId", binding.messageId());
        Map<String, Object> result = executeConnector.execute(instanceId, tenantId, input, ConnectorCallContext.process(dossierId));
        return result == null ? Map.of() : result;
    }

    private static UUID dossierId(DelegateExecution execution) {
        Object value = execution.getVariable(WorkflowVariables.DOSSIER_ID);
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value.toString());
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
    }
}

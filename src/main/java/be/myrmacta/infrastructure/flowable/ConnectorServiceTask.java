package be.myrmacta.infrastructure.flowable;

import be.myrmacta.domain.connector.model.ConnectorCallContext;
import be.myrmacta.domain.connector.port.in.ExecuteConnectorUseCase;
import be.myrmacta.domain.connector.port.in.ExecuteContractOperationUseCase;
import be.myrmacta.domain.dossier.port.in.GetDossierUseCase;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.expression.model.ExpressionResult;
import be.myrmacta.domain.expression.port.out.ExpressionEnginePort;
import be.myrmacta.domain.workflow.WorkflowVariables;
import be.myrmacta.domain.workflow.palette.BlockAttributeRules;
import be.myrmacta.infrastructure.config.TenantProperties;
import java.util.Map;
import java.util.UUID;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * BPMN service task delegate — reads {@code connectorInstanceId} (+ optional
 * {@code connectorInput}) and invokes {@link ExecuteConnectorUseCase} (DD-SIGNAL-HOOK).
 *
 * <p>TODO §112 (D-ORCH-REQUEST) : l'attribut <b>littéral</b> {@code flowable:connectorRequest} — une expression métier
 * bornée (LC2), validée au déploiement et revalidée ici — produit l'entrée du connecteur à partir du dossier (champs
 * déclarés non sensibles), du dernier {@code connectorResult} et des variables scalaires. Il prime sur la variable
 * {@code connectorInput}, qu'un utilisateur peut poser à la complétion d'une tâche ; il n'est jamais lu depuis une
 * variable.
 */
@Component("connectorServiceTask")
class ConnectorServiceTask implements JavaDelegate {

    private static final String DELEGATE = "connectorServiceTask";
    static final String CONNECTOR_REQUEST = "connectorRequest";
    static final String CONNECTOR_OPERATION = "connectorOperation";

    private final ExecuteConnectorUseCase executeConnectorUseCase;
    private final TenantProperties tenantProperties;
    private final ExpressionEnginePort expressionEngine;
    private final GetDossierUseCase getDossier;
    private final DossierTypeRepository dossierTypes;
    private final ObjectMapper objectMapper;
    private final ExecuteContractOperationUseCase contractOperations;

    /** Sans moteur d'expressions : un {@code connectorRequest} échoue fermé (tests du seul appel). */
    ConnectorServiceTask(ExecuteConnectorUseCase executeConnectorUseCase, TenantProperties tenantProperties) {
        this(executeConnectorUseCase, tenantProperties, null, null, null, null, null);
    }

    ConnectorServiceTask(
            ExecuteConnectorUseCase executeConnectorUseCase,
            TenantProperties tenantProperties,
            ExpressionEnginePort expressionEngine,
            GetDossierUseCase getDossier,
            DossierTypeRepository dossierTypes,
            ObjectMapper objectMapper) {
        this(executeConnectorUseCase, tenantProperties, expressionEngine, getDossier, dossierTypes, objectMapper, null);
    }

    @Autowired
    ConnectorServiceTask(
            ExecuteConnectorUseCase executeConnectorUseCase,
            TenantProperties tenantProperties,
            ExpressionEnginePort expressionEngine,
            GetDossierUseCase getDossier,
            DossierTypeRepository dossierTypes,
            ObjectMapper objectMapper,
            ExecuteContractOperationUseCase contractOperations) {
        this.executeConnectorUseCase = executeConnectorUseCase;
        this.tenantProperties = tenantProperties;
        this.expressionEngine = expressionEngine;
        this.getDossier = getDossier;
        this.dossierTypes = dossierTypes;
        this.objectMapper = objectMapper;
        this.contractOperations = contractOperations;
    }

    @Override
    public void execute(DelegateExecution execution) {
        String request = DeployedActivityParameters.getLiteral(execution, CONNECTOR_REQUEST);
        // TODO §158 (D-CONTRACT-EXECUTION) : une opération du contrat s'écrit dans le BPMN, jamais dans une variable.
        String operation = DeployedActivityParameters.getLiteral(execution, CONNECTOR_OPERATION);
        // TODO §112 (revue M3) : une requête construite par le BPMN ne part que vers l'instance écrite dans le BPMN.
        Object instanceIdVar = request != null || operation != null
                ? DeployedActivityParameters.getLiteral(execution, "connectorInstanceId")
                : DeployedActivityParameters.get(execution, "connectorInstanceId");
        if (instanceIdVar == null) {
            throw new IllegalArgumentException(request != null || operation != null
                    ? "connectorInstanceId must be a literal flowable:connectorInstanceId attribute with connectorRequest "
                            + "or connectorOperation"
                    : "connectorInstanceId process variable is required");
        }
        UUID instanceId = UUID.fromString(instanceIdVar.toString());

        String tenantId = tenantProperties.id();

        if (operation != null) {
            if (contractOperations == null) {
                throw new IllegalStateException("flowable:connectorOperation cannot be executed on this instance");
            }
            // Les arguments (pathParams, query, headers, body) viennent de connectorRequest ; la variable connectorInput,
            // posable à une complétion de tâche, n'est jamais lue.
            Map<String, Object> arguments = request != null
                    ? evaluateRequest(execution, request, instanceIdVar.toString())
                    : Map.of();
            Map<String, Object> contractResult = contractOperations.execute(
                    instanceId, tenantId, operation, arguments, ConnectorCallContext.processWithBuiltRequest(dossierId(execution)));
            if (contractResult != null && !contractResult.isEmpty()) {
                execution.setVariable("connectorResult", contractResult);
            }
            return;
        }

        Map<String, Object> input = request != null
                ? evaluateRequest(execution, request, instanceIdVar.toString())
                : connectorInput(execution);
        UUID dossierId = dossierId(execution);
        ConnectorCallContext context = request != null
                ? ConnectorCallContext.processWithBuiltRequest(dossierId)
                : ConnectorCallContext.process(dossierId);

        Map<String, Object> result = executeConnectorUseCase.execute(instanceId, tenantId, input, context);
        if (result != null && !result.isEmpty()) {
            execution.setVariable("connectorResult", result);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> connectorInput(DelegateExecution execution) {
        return execution.getVariable("connectorInput") instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> evaluateRequest(DelegateExecution execution, String request, String instanceId) {
        String activity = execution.getCurrentActivityId();
        if (expressionEngine == null) {
            throw new IllegalStateException("connectorRequest of " + activity + " cannot be evaluated on this instance");
        }
        // Défense en profondeur : un BPMN déployé sans passer par le parseur (ressource classpath, import direct) garde les
        // mêmes règles de forme et de langage qu'au déploiement.
        BlockAttributeRules.validate(
                activity, DELEGATE, Map.of(CONNECTOR_REQUEST, request, "connectorInstanceId", instanceId));
        Map<String, Object> context = BusinessExpressionContext.forExecution(
                execution, getDossier, dossierTypes, tenantProperties, objectMapper).context();
        ExpressionResult result = expressionEngine.evaluate(request, context);
        if (!result.defined() || !(result.value() instanceof Map<?, ?> map)) {
            throw new IllegalStateException("connectorRequest of " + activity
                    + " must produce an object, e.g. {'method': 'POST', 'path': '/x', 'body': {...}}");
        }
        return (Map<String, Object>) map;
    }

    /**
     * TODO §101 (issue #205) : le dossier de l'exécution, variable plateforme réservée. Un process sans dossier valide
     * donne {@code null} : seuls les connecteurs qui en ont besoin ({@code document-storage}) refusent alors l'appel.
     */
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

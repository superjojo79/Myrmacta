package be.myrmacta.domain.connector.usecase;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ConnectorContractNotFoundException;
import be.myrmacta.domain.connector.contract.ConnectorContractViolationException;
import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec;
import be.myrmacta.domain.connector.contract.ContractMode;
import be.myrmacta.domain.connector.contract.SchemaViolation;
import be.myrmacta.domain.connector.model.ConnectorCallContext;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.model.ConnectorInstanceNotFoundException;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.port.in.ExecuteConnectorUseCase;
import be.myrmacta.domain.connector.port.in.ExecuteContractOperationUseCase;
import be.myrmacta.domain.connector.port.out.ConnectorContractRepository;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.connector.port.out.JsonSchemaValidator;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Exécution d'une opération du contrat (TODO §158, D-CONTRACT-EXECUTION). Le processus choisit une opération déclarée et
 * fournit des arguments ; la méthode, le chemin et le {@code Content-Type} viennent du contrat. La requête est validée avant
 * l'envoi (défaut {@code ENFORCE} : une requête invalide ne part jamais), la réponse après (défaut {@code WARN}). Le résultat
 * garde la forme {@code {status, body}} et gagne une clé {@code contract}.
 */
public final class ExecuteContractOperationUseCaseImpl implements ExecuteContractOperationUseCase {

    public static final String REQUEST_MODE_KEY = "contractRequestMode";
    public static final String RESPONSE_MODE_KEY = "contractResponseMode";

    private static final Set<String> ARGUMENTS = Set.of("pathParams", "query", "headers", "body");

    private final ConnectorInstanceRepository instances;
    private final ConnectorContractRepository contracts;
    private final JsonSchemaValidator validator;
    private final ExecuteConnectorUseCase execute;

    public ExecuteContractOperationUseCaseImpl(
            ConnectorInstanceRepository instances,
            ConnectorContractRepository contracts,
            JsonSchemaValidator validator,
            ExecuteConnectorUseCase execute) {
        this.instances = Objects.requireNonNull(instances, "instances");
        this.contracts = Objects.requireNonNull(contracts, "contracts");
        this.validator = Objects.requireNonNull(validator, "validator");
        this.execute = Objects.requireNonNull(execute, "execute");
    }

    @Override
    public Map<String, Object> execute(
            UUID instanceId, String tenantId, String operationId, Map<String, Object> arguments, ConnectorCallContext context) {
        Objects.requireNonNull(context, "context");
        if (!context.requestBuiltByProcess()) {
            throw new IllegalArgumentException("a contract operation is called only from a process");
        }
        ConnectorInstanceData instance = instances
                .findByIdAndTenantId(instanceId, tenantId)
                .filter(ConnectorInstanceData::enabled)
                .orElseThrow(() -> new ConnectorInstanceNotFoundException(instanceId));
        if (!ManageConnectorContractUseCaseImpl.HTTP_REST_TYPE.equals(instance.connectorType())) {
            throw new ConnectorValidationException("Only an http-rest instance carries a contract");
        }
        Object baseUrl = instance.config().get("baseUrl");
        if (baseUrl == null || baseUrl.toString().isBlank()) {
            throw new ConnectorValidationException("a contract operation requires the instance to have a baseUrl");
        }
        ContractMode requestMode = mode(instance, REQUEST_MODE_KEY, ContractMode.ENFORCE);
        ContractMode responseMode = mode(instance, RESPONSE_MODE_KEY, ContractMode.WARN);

        ConnectorContract contract = contracts
                .findActive(tenantId, instanceId)
                .orElseThrow(() -> new ConnectorContractNotFoundException(instanceId));
        ConnectorOperation operation = contract.operation(operationId)
                .orElseThrow(() -> new ConnectorValidationException(
                        "operation " + safe(operationId) + " is not declared in the contract of this instance"));
        Map<String, Object> args = arguments(arguments, operationId);

        List<Violation> violations = new ArrayList<>();
        if (requestMode != ContractMode.OFF) {
            List<SchemaViolation> request = validateRequest(contract, operation, args);
            if (!request.isEmpty() && requestMode == ContractMode.ENFORCE) {
                throw new ConnectorContractViolationException("request", operationId, request);
            }
            request.forEach(v -> violations.add(new Violation("request", v)));
        }

        Map<String, Object> result = execute.execute(instanceId, tenantId, input(operation, args), context);

        if (responseMode != ContractMode.OFF) {
            List<SchemaViolation> response = validateResponse(contract, operation, result);
            if (!response.isEmpty() && responseMode == ContractMode.ENFORCE) {
                throw new ConnectorContractViolationException("response", operationId, response);
            }
            response.forEach(v -> violations.add(new Violation("response", v)));
        }
        Map<String, Object> enriched = new LinkedHashMap<>(result);
        enriched.put("contract", report(operationId, violations));
        return enriched;
    }

    // ---- entrée -------------------------------------------------------------------------------------------------

    private static Map<String, Object> arguments(Map<String, Object> raw, String operationId) {
        Map<String, Object> args = raw == null ? Map.of() : raw;
        for (String key : args.keySet()) {
            if (!ARGUMENTS.contains(key)) {
                throw new ConnectorValidationException("argument " + safe(key) + " is not allowed on operation "
                        + safe(operationId) + ": the method and the path come from the contract "
                        + "(pathParams, query, headers and body only)");
            }
        }
        for (String key : List.of("pathParams", "query", "headers")) {
            if (args.get(key) != null && !(args.get(key) instanceof Map<?, ?>)) {
                throw new ConnectorValidationException("argument " + key + " must be an object");
            }
        }
        return args;
    }

    private static Map<String, Object> input(ConnectorOperation operation, Map<String, Object> args) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("method", operation.method());
        input.put("path", operation.pathTemplate());
        copyIfPresent(args, input, "pathParams");
        copyIfPresent(args, input, "query");
        Map<String, Object> headers = new LinkedHashMap<>();
        if (args.get("headers") instanceof Map<?, ?> given) {
            given.forEach((name, value) -> {
                if (name instanceof String text && !"content-type".equals(text.toLowerCase(Locale.ROOT))) {
                    headers.put(text, value);
                }
            });
        }
        if (operation.requestBody() != null && args.get("body") != null) {
            headers.put("Content-Type", operation.requestBody().contentType());
            input.put("body", args.get("body"));
        }
        if (!headers.isEmpty()) {
            input.put("headers", headers);
        }
        return input;
    }

    private static void copyIfPresent(Map<String, Object> from, Map<String, Object> to, String key) {
        if (from.get(key) != null) {
            to.put(key, from.get(key));
        }
    }

    // ---- validation ---------------------------------------------------------------------------------------------

    private List<SchemaViolation> validateRequest(ConnectorContract contract, ConnectorOperation op, Map<String, Object> args) {
        List<SchemaViolation> violations = new ArrayList<>();
        String base = contract.sha256() + ":" + op.operationId() + ":";
        part(violations, "$.pathParams", base + "path", contract, op.pathParams(), args.get("pathParams"));
        part(violations, "$.query", base + "query", contract, op.query(), args.get("query"));
        part(violations, "$.headers", base + "headers", contract, op.headers(), headers(op, args.get("headers")));
        if (op.requestBody() != null) {
            if (args.get("body") == null) {
                if (Boolean.TRUE.equals(op.requestBody().required())) {
                    violations.add(new SchemaViolation("$.body", "required"));
                }
            } else {
                violations.addAll(prefix("$.body", validator.validate(
                        base + "body", contract.schemas(), op.requestBody().schema(), args.get("body"))));
            }
        } else if (args.get("body") != null) {
            violations.add(new SchemaViolation("$.body", "not declared by the operation"));
        }
        return violations;
    }

    private void part(
            List<SchemaViolation> violations,
            String path,
            String key,
            ConnectorContract contract,
            Map<String, Object> schema,
            Object value) {
        if (schema == null) {
            return;
        }
        Object actual = value == null ? Map.of() : value;
        violations.addAll(prefix(path, validator.validate(key, contract.schemas(), schema, actual)));
    }

    /** Les noms d'en-tête ne sont pas sensibles à la casse : ils sont ramenés à la casse déclarée avant validation. */
    private static Object headers(ConnectorOperation op, Object given) {
        if (!(given instanceof Map<?, ?> map) || op.headers() == null
                || !(op.headers().get("properties") instanceof Map<?, ?> declared)) {
            return given;
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        map.forEach((name, value) -> {
            String key = String.valueOf(name);
            for (Object declaredName : declared.keySet()) {
                if (declaredName.toString().equalsIgnoreCase(key)) {
                    key = declaredName.toString();
                    break;
                }
            }
            normalized.put(key, value);
        });
        return normalized;
    }

    private List<SchemaViolation> validateResponse(ConnectorContract contract, ConnectorOperation op, Map<String, Object> result) {
        Object status = result.get("status");
        String code = status == null ? "" : String.valueOf(status);
        BodySpec spec = op.responses().containsKey(code) ? op.responses().get(code) : op.responses().get("default");
        if (spec == null && !op.responses().containsKey(code) && !op.responses().containsKey("default")) {
            return List.of(new SchemaViolation("$.status", "status " + safe(code) + " is not declared"));
        }
        if (spec == null || spec.schema() == null) {
            return List.of();
        }
        Object body = result.get("body");
        String key = contract.sha256() + ":" + op.operationId() + ":response:" + (op.responses().containsKey(code) ? code : "default");
        return prefix("$.body", validator.validateJsonText(key, contract.schemas(), spec.schema(), body == null ? "" : body.toString()));
    }

    private static List<SchemaViolation> prefix(String path, List<SchemaViolation> violations) {
        return violations.stream()
                .map(v -> new SchemaViolation(v.path().startsWith("$") ? path + v.path().substring(1) : path + "." + v.path(), v.rule()))
                .toList();
    }

    private static Map<String, Object> report(String operationId, List<Violation> violations) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("operation", operationId);
        report.put("valid", violations.isEmpty());
        report.put("violations", violations.stream().limit(JsonSchemaValidator.MAX_VIOLATIONS).map(v -> {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("side", v.side());
            entry.put("path", v.violation().path());
            entry.put("rule", v.violation().rule());
            return entry;
        }).toList());
        return report;
    }

    private static ContractMode mode(ConnectorInstanceData instance, String key, ContractMode defaultMode) {
        return ContractMode.parse(instance.config().get(key), defaultMode);
    }

    private static String safe(String value) {
        String text = value == null ? "" : value.length() > 64 ? value.substring(0, 64) + "..." : value;
        return text.replaceAll("[^\\p{Print}]", "?");
    }

    private record Violation(String side, SchemaViolation violation) {}
}

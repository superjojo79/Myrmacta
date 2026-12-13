package be.myrmacta.domain.connector.usecase;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec;
import be.myrmacta.domain.connector.contract.UiReadException;
import be.myrmacta.domain.connector.contract.UiReadException.Reason;
import be.myrmacta.domain.connector.contract.UiReads;
import be.myrmacta.domain.connector.model.ConnectorCallContext;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.in.ExecuteConnectorUseCase;
import be.myrmacta.domain.connector.port.in.ExecuteUiReadUseCase;
import be.myrmacta.domain.connector.port.out.ConnectorContractRepository;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.connector.port.out.JsonSchemaValidator;
import be.myrmacta.domain.connector.port.out.ResponseProjector;
import be.myrmacta.domain.connector.port.out.ResponseTooComplexException;
import be.myrmacta.domain.connector.port.out.UiReadsReader;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Lecture exposée à l'interface applicative. Contrairement à {@link ExecuteContractOperationUseCaseImpl},
 * l'appelant est un utilisateur de l'interface, pas un processus : seules les opérations GET marquées {@code uiReads} sont
 * appelables, par un membre d'un groupe autorisé, avec une entrée limitée à {@code pathParams} et {@code query} validée contre
 * le contrat sans appel possible à la désactiver. La sortie ne contient que {@code status} et le corps réduit au schéma de la
 * réponse 2xx : ni en-têtes, ni détail d'erreur du service.
 */
public final class ExecuteUiReadUseCaseImpl implements ExecuteUiReadUseCase {

    public static final int MAX_BODY_CHARS = 1_000_000;

    private static final Set<String> ARGUMENTS = Set.of("pathParams", "query");

    private final ConnectorInstanceRepository instances;
    private final ConnectorContractRepository contracts;
    private final JsonSchemaValidator validator;
    private final ExecuteConnectorUseCase execute;
    private final ResponseProjector projector;
    private final UiReadsReader reader;
    private final UserGroupsUseCase groups;

    public ExecuteUiReadUseCaseImpl(
            ConnectorInstanceRepository instances,
            ConnectorContractRepository contracts,
            JsonSchemaValidator validator,
            ExecuteConnectorUseCase execute,
            ResponseProjector projector,
            UiReadsReader reader,
            UserGroupsUseCase groups) {
        this.instances = Objects.requireNonNull(instances, "instances");
        this.contracts = Objects.requireNonNull(contracts, "contracts");
        this.validator = Objects.requireNonNull(validator, "validator");
        this.execute = Objects.requireNonNull(execute, "execute");
        this.projector = Objects.requireNonNull(projector, "projector");
        this.reader = Objects.requireNonNull(reader, "reader");
        this.groups = Objects.requireNonNull(groups, "groups");
    }

    @Override
    public Map<String, Object> read(
            String tenantId, String userId, UUID instanceId, String operationId, Map<String, Object> arguments) {
        ConnectorInstanceData instance = instances
                .findByIdAndTenantId(instanceId, tenantId)
                .filter(ConnectorInstanceData::enabled)
                .filter(i -> ManageConnectorContractUseCaseImpl.HTTP_REST_TYPE.equals(i.connectorType()))
                .orElseThrow(() -> new UiReadException(Reason.NOT_EXPOSED));
        UiReads reads;
        try {
            reads = reader.of(instance.config());
        } catch (IllegalArgumentException e) {
            throw new UiReadException(Reason.NOT_EXPOSED);
        }
        List<String> allowed = operationId == null ? List.of() : reads.rolesOf(operationId);
        if (allowed.isEmpty()) {
            throw new UiReadException(Reason.NOT_EXPOSED);
        }
        Set<String> member = userId == null || userId.isBlank() ? Set.of() : groups.groupsOf(userId);
        if (allowed.stream().noneMatch(member::contains)) {
            throw new UiReadException(Reason.FORBIDDEN);
        }
        ConnectorContract contract = contracts.findActive(tenantId, instanceId).orElseThrow(() -> new UiReadException(Reason.NOT_EXPOSED));
        ConnectorOperation operation = contract.operation(operationId).orElseThrow(() -> new UiReadException(Reason.NOT_EXPOSED));
        if (!"GET".equalsIgnoreCase(operation.method())) {
            throw new UiReadException(Reason.NOT_EXPOSED);
        }
        Map<String, Object> responseSchema = responseSchema(operation)
                .orElseThrow(() -> new UiReadException(Reason.NOT_EXPOSED));

        Map<String, Object> args = arguments(arguments);
        validate(contract, operation, args);

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("method", operation.method());
        input.put("path", operation.pathTemplate());
        if (args.get("pathParams") != null) {
            input.put("pathParams", args.get("pathParams"));
        }
        if (args.get("query") != null) {
            input.put("query", args.get("query"));
        }
        Map<String, Object> result;
        try {
            result = execute.execute(instanceId, tenantId, input, ConnectorCallContext.direct());
        } catch (IllegalArgumentException e) {
            throw new UiReadException(Reason.INVALID_INPUT);
        } catch (RuntimeException e) {
            throw new UiReadException(Reason.UNAVAILABLE);
        }
        if (!(result.get("status") instanceof Number status) || status.intValue() < 200 || status.intValue() > 299) {
            throw new UiReadException(Reason.UNAVAILABLE);
        }
        String body = result.get("body") == null ? "" : result.get("body").toString();
        if (body.length() > MAX_BODY_CHARS) {
            throw new UiReadException(Reason.TOO_LARGE);
        }
        String projected;
        try {
            projected = projector.project(contract.schemas(), responseSchema, body);
        } catch (ResponseTooComplexException e) {
            throw new UiReadException(Reason.TOO_LARGE);
        } catch (IllegalArgumentException e) {
            throw new UiReadException(Reason.UNAVAILABLE);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", status.intValue());
        out.put("body", projected);
        return out;
    }

    /** Le schéma de la réponse « 200 », sinon celui du plus petit statut 2xx qui en déclare un. */
    private static Optional<Map<String, Object>> responseSchema(ConnectorOperation operation) {
        BodySpec ok = operation.responses().get("200");
        if (ok != null && ok.schema() != null) {
            return Optional.of(ok.schema());
        }
        Map<String, BodySpec> sorted = new TreeMap<>(operation.responses());
        return sorted.entrySet().stream()
                .filter(e -> e.getKey().matches("2\\d\\d") && e.getValue() != null && e.getValue().schema() != null)
                .map(e -> e.getValue().schema())
                .findFirst();
    }

    private static Map<String, Object> arguments(Map<String, Object> raw) {
        Map<String, Object> args = raw == null ? Map.of() : raw;
        for (String key : args.keySet()) {
            if (!ARGUMENTS.contains(key)) {
                throw new UiReadException(Reason.INVALID_INPUT);
            }
        }
        for (String key : ARGUMENTS) {
            if (args.get(key) != null && !(args.get(key) instanceof Map<?, ?>)) {
                throw new UiReadException(Reason.INVALID_INPUT);
            }
        }
        return args;
    }

    private void validate(ConnectorContract contract, ConnectorOperation op, Map<String, Object> args) {
        String base = contract.sha256() + ":" + op.operationId() + ":";
        check(base + "path", contract, op.pathParams(), args.get("pathParams"));
        check(base + "query", contract, op.query(), args.get("query"));
    }

    private void check(String key, ConnectorContract contract, Map<String, Object> schema, Object value) {
        if (schema == null) {
            return;
        }
        if (!validator.validate(key, contract.schemas(), schema, value == null ? Map.of() : value).isEmpty()) {
            throw new UiReadException(Reason.INVALID_INPUT);
        }
    }
}

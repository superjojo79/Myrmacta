package be.myrmacta.domain.connector.usecase;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ConnectorContractNotFoundException;
import be.myrmacta.domain.connector.contract.ContractDigest;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.contract.ContractRules;
import be.myrmacta.domain.connector.contract.ExposedReadChanges;
import be.myrmacta.domain.connector.contract.UiReads;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.model.ConnectorInstanceNotFoundException;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.port.in.ManageConnectorContractUseCase;
import be.myrmacta.domain.connector.port.out.ConnectorContractRepository;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.connector.port.out.JsonSchemaChecker;
import be.myrmacta.domain.connector.port.out.UiReadsAudit;
import be.myrmacta.domain.connector.port.out.UiReadsReader;
import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Contrat d'une instance {@code http-rest} (TODO §158, D-CONTRACT-OPERATIONS). Écriture : {@code TENANT_ADMIN} ou {@code API_SERVICE} (outils MCP, comme les instances) ; lecture :
 * {@code TENANT_ADMIN}, {@code WORKFLOW_ADMIN} ou {@code API_SERVICE} (outils MCP de conception). Une révision est validée par {@link ContractRules} puis par le
 * {@link JsonSchemaChecker} avant d'être ajoutée ; la précédente reste lisible.
 */
public final class ManageConnectorContractUseCaseImpl implements ManageConnectorContractUseCase {

    /** Seul type de connecteur qui porte un contrat (les autres n'appellent pas de service REST décrit par opérations). */
    public static final String HTTP_REST_TYPE = "http-rest";

    private final ConnectorInstanceRepository instances;
    private final ConnectorContractRepository contracts;
    private final JsonSchemaChecker schemaChecker;
    private final TenantAdminGuard guard;
    private final Clock clock;
    private final UiReadsReader uiReads;
    private final UiReadsAudit audit;

    public ManageConnectorContractUseCaseImpl(
            ConnectorInstanceRepository instances,
            ConnectorContractRepository contracts,
            JsonSchemaChecker schemaChecker,
            TenantAdminGuard guard,
            Clock clock,
            UiReadsReader uiReads,
            UiReadsAudit audit) {
        this.instances = Objects.requireNonNull(instances, "instances");
        this.contracts = Objects.requireNonNull(contracts, "contracts");
        this.schemaChecker = Objects.requireNonNull(schemaChecker, "schemaChecker");
        this.guard = Objects.requireNonNull(guard, "guard");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.uiReads = Objects.requireNonNull(uiReads, "uiReads");
        this.audit = Objects.requireNonNull(audit, "audit");
    }

    @Override
    public ConnectorContract replace(UUID instanceId, String tenantId, ContractDraft draft, AccessContext.User actor) {
        guard.requireTenantAdminOrApiService(actor);
        ConnectorInstanceData instance = instance(instanceId, tenantId);
        check(draft);
        List<String> redefined = redefined(instance, tenantId, draft);
        ConnectorContract stored = contracts.appendRevision(
                tenantId, instanceId, draft, ContractDigest.of(draft), clock.instant(), actor.userId());
        redefined.forEach(operationId -> audit.exposedReadRedefined(instanceId, operationId, actor.userId()));
        return stored;
    }

    @Override
    public List<String> exposedReadsRedefinedBy(UUID instanceId, String tenantId, ContractDraft draft, AccessContext.User actor) {
        guard.requireTenantAdminOrApiService(actor);
        ConnectorInstanceData instance = instance(instanceId, tenantId);
        Objects.requireNonNull(draft, "draft");
        return redefined(instance, tenantId, draft);
    }

    private List<String> redefined(ConnectorInstanceData instance, String tenantId, ContractDraft draft) {
        UiReads reads;
        try {
            reads = uiReads.of(instance.config());
        } catch (IllegalArgumentException e) {
            return List.of(); // un marquage invalide n'expose rien (le cas d'usage de lecture le refuse)
        }
        if (reads.isEmpty()) {
            return List.of();
        }
        return ExposedReadChanges.of(reads, contracts.findActive(tenantId, instance.id()).map(ConnectorContract::content).orElse(null), draft);
    }

    @Override
    public void validate(UUID instanceId, String tenantId, ContractDraft draft, AccessContext.User actor) {
        guard.requireTenantAdminOrApiService(actor);
        instance(instanceId, tenantId);
        check(draft);
    }

    @Override
    public ConnectorContract get(UUID instanceId, String tenantId, AccessContext.User actor) {
        guard.requireTenantOrWorkflowAdminOrApiService(actor);
        instance(instanceId, tenantId);
        return contracts.findActive(tenantId, instanceId).orElseThrow(() -> new ConnectorContractNotFoundException(instanceId));
    }

    @Override
    public ConnectorContract getRevision(UUID instanceId, String tenantId, int revision, AccessContext.User actor) {
        guard.requireTenantOrWorkflowAdminOrApiService(actor);
        instance(instanceId, tenantId);
        return contracts.findRevision(tenantId, instanceId, revision)
                .orElseThrow(() -> new ConnectorContractNotFoundException(instanceId, revision));
    }

    @Override
    public List<ConnectorContract> history(UUID instanceId, String tenantId, AccessContext.User actor) {
        guard.requireTenantOrWorkflowAdminOrApiService(actor);
        instance(instanceId, tenantId);
        return contracts.history(tenantId, instanceId);
    }

    private void check(ContractDraft draft) {
        Objects.requireNonNull(draft, "draft");
        ContractRules.validate(draft);
        schemaChecker.check(draft);
    }

    private ConnectorInstanceData instance(UUID instanceId, String tenantId) {
        ConnectorInstanceData instance = instances
                .findByIdAndTenantId(instanceId, tenantId)
                .orElseThrow(() -> new ConnectorInstanceNotFoundException(instanceId));
        if (!HTTP_REST_TYPE.equals(instance.connectorType())) {
            throw new ConnectorValidationException("Only an " + HTTP_REST_TYPE + " instance carries a contract");
        }
        return instance;
    }
}

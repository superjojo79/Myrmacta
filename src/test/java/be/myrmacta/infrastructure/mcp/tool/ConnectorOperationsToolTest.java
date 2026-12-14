package be.myrmacta.infrastructure.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.port.in.ManageConnectorContractUseCase;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.mcp.McpAccessContextFactory;
import be.myrmacta.infrastructure.mcp.McpActorScope;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** TODO §158, D-CONTRACT-DESIGN-AID : lecture seule du contrat actif, gabarit des champs obligatoires. */
class ConnectorOperationsToolTest {

    private static final UUID INSTANCE = UUID.randomUUID();
    private static final AccessContext.User ACTOR = AccessContext.user("agent", Set.of("API_SERVICE"));

    private final ConnectorOperation create = new ConnectorOperation("createUser", "POST", "/users/{id}", "Create",
            Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string")), "required", List.of("id")),
            Map.of("type", "object", "properties", Map.of("page", Map.of("type", "integer")), "required", List.of("page")),
            Map.of("type", "object", "properties", Map.of("X-Tenant", Map.of("type", "string")), "required", List.of("X-Tenant")),
            new BodySpec("application/json", Map.of("type", "object",
                    "properties", Map.of("name", Map.of("type", "string"), "note", Map.of("type", "string")),
                    "required", List.of("name"))),
            Map.of());
    private final ConnectorOperation ping = new ConnectorOperation("ping", "GET", "/ping", null, null, null, null, null, Map.of());
    private final ContractDraft draft = new ContractDraft(Map.of("U", Map.of("type", "string")), List.of(create, ping));
    private String seenTenant;

    private final ManageConnectorContractUseCase manage = new ManageConnectorContractUseCase() {
        @Override
        public ConnectorContract replace(UUID id, String tenant, ContractDraft d, AccessContext.User actor) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ConnectorContract get(UUID id, String tenant, AccessContext.User actor) {
            seenTenant = tenant;
            assertThat(actor).isEqualTo(ACTOR);
            return new ConnectorContract(id, tenant, 3, true, draft, "abc", Instant.EPOCH, "admin");
        }

        @Override
        public ConnectorContract getRevision(UUID id, String tenant, int revision, AccessContext.User actor) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ConnectorContract> history(UUID id, String tenant, AccessContext.User actor) {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.List<String> exposedReadsRedefinedBy(UUID id, String tenant, ContractDraft d, AccessContext.User actor) {
            return java.util.List.of();
        }

        @Override
        public void validate(UUID id, String tenant, ContractDraft d, AccessContext.User actor) {
            throw new UnsupportedOperationException();
        }
    };

    private final ConnectorOperationsTool tool =
            new ConnectorOperationsTool(manage, new TenantProperties("tenant_x"), new McpAccessContextFactory());

    @Test
    @SuppressWarnings("unchecked")
    void listsOperationsOfTheActiveRevision() {
        Map<String, Object> result = McpActorScope.call(ACTOR, () -> tool.listConnectorOperations(INSTANCE.toString()));

        assertThat(seenTenant).isEqualTo("tenant_x");
        assertThat(result).containsEntry("revision", 3).containsEntry("sha256", "abc");
        List<Map<String, Object>> operations = (List<Map<String, Object>>) result.get("operations");
        assertThat(operations).hasSize(2);
        assertThat(operations.get(0)).containsEntry("operationId", "createUser").containsEntry("method", "POST")
                .containsEntry("pathTemplate", "/users/{id}").containsEntry("summary", "Create");
        assertThat(operations.get(1)).containsEntry("operationId", "ping");
    }

    @Test
    @SuppressWarnings("unchecked")
    void describesOneOperationWithARequiredFieldsSkeleton() {
        Map<String, Object> result =
                McpActorScope.call(ACTOR, () -> tool.describeConnectorOperation(INSTANCE.toString(), "createUser"));

        assertThat(result).containsEntry("revision", 3).containsEntry("operation", create)
                .containsEntry("schemas", draft.schemas());
        assertThat((Map<String, Object>) result.get("connectorRequestSkeleton")).isEqualTo(Map.of(
                "pathParams", Map.of("id", ""),
                "query", Map.of("page", 0),
                "headers", Map.of("X-Tenant", ""),
                "body", Map.of("name", "")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void skeletonOmitsWhatTheOperationDoesNotDeclare() {
        Map<String, Object> result =
                McpActorScope.call(ACTOR, () -> tool.describeConnectorOperation(INSTANCE.toString(), "ping"));

        assertThat((Map<String, Object>) result.get("connectorRequestSkeleton")).isEmpty();
    }

    @Test
    void unknownOperationIsRefused() {
        assertThatThrownBy(() -> McpActorScope.call(ACTOR, () -> tool.describeConnectorOperation(INSTANCE.toString(), "nope")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unknown operationId");
    }
}

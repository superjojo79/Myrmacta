package be.myrmacta.infrastructure.mcp.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.contract.OpenApiImportResult;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.port.in.ImportOpenApiContractUseCase;
import be.myrmacta.domain.connector.port.in.ManageConnectorContractUseCase;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.mcp.McpAccessContextFactory;
import be.myrmacta.infrastructure.mcp.McpActorScope;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** TODO §158, D-CONTRACT-DESIGN-AID : outils MCP de gestion du contrat (écriture, import, révisions). */
class ConnectorContractToolTest {

    private static final UUID INSTANCE = UUID.randomUUID();
    private static final AccessContext.User ACTOR = AccessContext.user("agent", Set.of("API_SERVICE"));
    private final List<String> calls = new ArrayList<>();
    private ContractDraft lastDraft;
    private String lastTag;
    private Set<String> lastIds;
    private byte[] lastDocument;

    private final ConnectorOperation ping = new ConnectorOperation("ping", "GET", "/ping", "Ping", null, null, null, null, Map.of());
    private final ContractDraft draft = new ContractDraft(Map.of(), List.of(ping));

    private ConnectorContract contract(int revision, boolean active) {
        return new ConnectorContract(INSTANCE, "tenant_x", revision, active, draft, "sha" + revision, Instant.EPOCH, "admin");
    }

    private final ManageConnectorContractUseCase manage = new ManageConnectorContractUseCase() {
        @Override
        public ConnectorContract replace(UUID id, String tenant, ContractDraft d, AccessContext.User actor) {
            calls.add("replace:" + tenant + ":" + actor.userId());
            lastDraft = d;
            return contract(2, true);
        }

        @Override
        public ConnectorContract get(UUID id, String tenant, AccessContext.User actor) {
            calls.add("get");
            return contract(2, true);
        }

        @Override
        public ConnectorContract getRevision(UUID id, String tenant, int revision, AccessContext.User actor) {
            calls.add("getRevision:" + revision);
            return contract(revision, false);
        }

        @Override
        public List<ConnectorContract> history(UUID id, String tenant, AccessContext.User actor) {
            calls.add("history");
            return List.of(contract(2, true), contract(1, false));
        }

        @Override
        public java.util.List<String> exposedReadsRedefinedBy(UUID id, String tenant, ContractDraft d, AccessContext.User actor) {
            return java.util.List.of("getClient");
        }

        @Override
        public void validate(UUID id, String tenant, ContractDraft d, AccessContext.User actor) {
            calls.add("validate");
            lastDraft = d;
        }
    };

    private final OpenApiImportResult result = new OpenApiImportResult(draft,
            List.of(new OpenApiImportResult.SkippedOperation("PUT", "/x", "reason")), List.of("warn"), 1, 2);

    private final ImportOpenApiContractUseCase importer = new ImportOpenApiContractUseCase() {
        @Override
        public OpenApiImportResult preview(UUID id, String tenant, byte[] document, String tag, Set<String> ids, AccessContext.User actor) {
            calls.add("preview");
            capture(document, tag, ids);
            return result;
        }

        @Override
        public Applied apply(UUID id, String tenant, byte[] document, String tag, Set<String> ids, AccessContext.User actor) {
            calls.add("apply");
            capture(document, tag, ids);
            return new Applied(contract(3, true), result);
        }
    };

    private void capture(byte[] document, String tag, Set<String> ids) {
        lastDocument = document;
        lastTag = tag;
        lastIds = ids;
    }

    private final ConnectorContractTool tool = new ConnectorContractTool(manage, importer,
            new TenantProperties("tenant_x"), new McpAccessContextFactory(), JsonMapper.builder().build());

    private <T> T asAgent(java.util.function.Supplier<T> action) {
        return McpActorScope.call(ACTOR, action);
    }

    @Test
    void readsTheActiveRevisionOrAGivenOne() {
        var active = asAgent(() -> tool.getConnectorContract(INSTANCE.toString(), null));
        var old = asAgent(() -> tool.getConnectorContract(INSTANCE.toString(), 1));

        assertThat(active).containsEntry("revision", 2).containsEntry("active", true).containsEntry("sha256", "sha2")
                .containsEntry("createdBy", "admin").containsEntry("createdAt", Instant.EPOCH.toString())
                .containsEntry("operations", List.of(ping)).containsEntry("schemas", Map.of());
        assertThat(old).containsEntry("revision", 1).containsEntry("active", false);
        assertThat(calls).containsExactly("get", "getRevision:1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void listsRevisionsWithTheirOperationCount() {
        var result = asAgent(() -> tool.listConnectorContractRevisions(INSTANCE.toString()));

        var rows = (List<Map<String, Object>>) result.get("revisions");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("revision", 2).containsEntry("active", true).containsEntry("operations", 1);
        assertThat(rows.get(1)).containsEntry("revision", 1).containsEntry("active", false);
    }

    private static Map<String, Object> pingContract() {
        return Map.of("operations", List.of(Map.of("operationId", "ping", "method", "GET", "pathTemplate", "/ping")));
    }

    @Test
    void definesARevisionOrOnlyValidatesInDryRun() {
        var dry = asAgent(() -> tool.defineConnectorContract(INSTANCE.toString(), pingContract(), true));
        assertThat(dry).containsEntry("dryRun", true).containsEntry("valid", true).containsEntry("operations", 1)
                .containsEntry("exposedReadsRedefined", java.util.List.of("getClient"));
        assertThat(calls).containsExactly("validate");
        assertThat(lastDraft.operations()).extracting(ConnectorOperation::operationId).containsExactly("ping");

        calls.clear();
        var stored = asAgent(() -> tool.defineConnectorContract(INSTANCE.toString(), pingContract(), false));
        assertThat(stored).containsEntry("dryRun", false).containsEntry("revision", 2).containsEntry("operations", 1);
        assertThat(calls).containsExactly("replace:tenant_x:agent");

        calls.clear();
        asAgent(() -> tool.defineConnectorContract(INSTANCE.toString(), pingContract(), null));
        assertThat(calls).containsExactly("replace:tenant_x:agent");
    }

    @Test
    void refusesUnknownFieldsAndMissingContract() {
        assertThatThrownBy(() -> asAgent(() -> tool.defineConnectorContract(INSTANCE.toString(),
                Map.of("operations", List.of(), "oops", 1), false)))
                .isInstanceOf(ConnectorValidationException.class).hasMessageContaining("unreadable");
        assertThatThrownBy(() -> asAgent(() -> tool.defineConnectorContract(INSTANCE.toString(), null, false)))
                .isInstanceOf(ConnectorValidationException.class).hasMessageContaining("required");
        assertThat(calls).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void importPreviewsByDefaultAndReportsWhatWasDropped() {
        var preview = asAgent(() -> tool.importOpenApiContract(INSTANCE.toString(), "openapi: 3.0.0", "pets", List.of("a", "b"), null));

        assertThat(calls).containsExactly("preview");
        assertThat(new String(lastDocument, java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("openapi: 3.0.0");
        assertThat(lastTag).isEqualTo("pets");
        assertThat(lastIds).containsExactly("a", "b");
        assertThat(preview).containsEntry("dryRun", true).containsEntry("schemas", 0).containsEntry("ignoredServers", 1)
                .containsEntry("ignoredSecuritySchemes", 2).containsEntry("warnings", List.of("warn"))
                .doesNotContainKey("sha256");
        assertThat((List<Map<String, Object>>) preview.get("operations")).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("operationId", "ping").containsEntry("method", "GET")
                        .containsEntry("pathTemplate", "/ping").containsEntry("summary", "Ping"));
        assertThat((List<?>) preview.get("skipped")).hasSize(1);
    }

    @Test
    void importStoresARevisionOnlyWhenDryRunIsFalse() {
        var applied = asAgent(() -> tool.importOpenApiContract(INSTANCE.toString(), "x", null, null, false));

        assertThat(calls).containsExactly("apply");
        assertThat(lastIds).isEmpty();
        assertThat(applied).containsEntry("dryRun", false).containsEntry("revision", 3).containsEntry("sha256", "sha3");

        calls.clear();
        var explicit = asAgent(() -> tool.importOpenApiContract(INSTANCE.toString(), "x", null, null, true));
        assertThat(calls).containsExactly("preview");
        assertThat(explicit).containsEntry("dryRun", true);
    }

    @Test
    void importWithoutDocumentIsPassedEmptyToTheUseCase() {
        asAgent(() -> tool.importOpenApiContract(INSTANCE.toString(), null, null, null, true));

        assertThat(lastDocument).isEmpty();
    }
}

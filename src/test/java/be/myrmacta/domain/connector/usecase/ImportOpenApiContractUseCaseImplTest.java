package be.myrmacta.domain.connector.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.contract.OpenApiImportResult;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.port.in.ManageConnectorContractUseCase;
import be.myrmacta.domain.connector.port.out.OpenApiContractReader;
import be.myrmacta.domain.dossier.model.AccessContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** TODO §158 : l'import passe par le cas d'usage de gestion (droits, instance, règles) et ne stocke que le contrat. */
class ImportOpenApiContractUseCaseImplTest {

    private static final String TENANT = "t1";
    private final UUID instance = UUID.randomUUID();
    private final AccessContext.User admin = AccessContext.user("admin", Set.of("TENANT_ADMIN"));
    private final List<String> calls = new ArrayList<>();
    private final ContractDraft oneOperation = new ContractDraft(Map.of(), List.of(
            new ConnectorOperation("ping", "GET", "/ping", null, null, null, null, null, Map.of())));
    private OpenApiImportResult next = new OpenApiImportResult(oneOperation, List.of(), List.of("w"), 0, 0);
    private String seenTag;
    private Set<String> seenIds;

    private final OpenApiContractReader reader = (document, tag, ids) -> {
        seenTag = tag;
        seenIds = ids;
        return next;
    };

    private final ManageConnectorContractUseCase manage = new ManageConnectorContractUseCase() {
        @Override
        public ConnectorContract replace(UUID id, String tenant, ContractDraft draft, AccessContext.User actor) {
            calls.add("replace");
            return new ConnectorContract(id, tenant, 1, true, draft, "sha", Instant.EPOCH, "admin");
        }

        @Override
        public ConnectorContract get(UUID id, String tenant, AccessContext.User actor) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ConnectorContract getRevision(UUID id, String tenant, int revision, AccessContext.User actor) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ConnectorContract> history(UUID id, String tenant, AccessContext.User actor) {
            calls.add("history");
            return List.of();
        }

        @Override
        public java.util.List<String> exposedReadsRedefinedBy(UUID id, String tenant, ContractDraft d, AccessContext.User actor) {
            return java.util.List.of();
        }

        @Override
        public void validate(UUID id, String tenant, ContractDraft draft, AccessContext.User actor) {
            calls.add("validate");
        }
    };

    private final ImportOpenApiContractUseCaseImpl useCase = new ImportOpenApiContractUseCaseImpl(reader, manage);

    @Test
    void preview_validatesWithoutStoring_andPassesFilters() {
        OpenApiImportResult result = useCase.preview(instance, TENANT, new byte[] {1}, "pets", Set.of("a"), admin);

        assertThat(result).isSameAs(next);
        assertThat(calls).containsExactly("validate");
        assertThat(seenTag).isEqualTo("pets");
        assertThat(seenIds).containsExactly("a");
    }

    @Test
    void preview_withoutOperations_stillChecksRightsAndInstance() {
        next = new OpenApiImportResult(new ContractDraft(Map.of(), List.of()), List.of(), List.of(), 0, 0);

        assertThat(useCase.preview(instance, TENANT, new byte[] {1}, null, null, admin).draft().operations()).isEmpty();
        assertThat(calls).containsExactly("history");
        assertThat(seenIds).isEmpty();
    }

    @Test
    void apply_storesARevisionThroughTheManagementUseCase() {
        var applied = useCase.apply(instance, TENANT, new byte[] {1}, null, Set.of(), admin);

        assertThat(calls).containsExactly("replace");
        assertThat(applied.contract().revision()).isEqualTo(1);
        assertThat(applied.result()).isSameAs(next);
    }

    @Test
    void apply_refusesAnImportWithNoOperation() {
        next = new OpenApiImportResult(new ContractDraft(Map.of(), List.of()), List.of(), List.of(), 0, 0);

        assertThatThrownBy(() -> useCase.apply(instance, TENANT, new byte[] {1}, null, Set.of(), admin))
                .isInstanceOf(ConnectorValidationException.class)
                .hasMessageContaining("no operation");
        assertThat(calls).isEmpty();
    }

    @Test
    void refusesEmptyAndOversizedDocumentsBeforeReading() {
        assertThatThrownBy(() -> useCase.preview(instance, TENANT, new byte[0], null, Set.of(), admin))
                .hasMessageContaining("empty");
        assertThatThrownBy(() -> useCase.preview(instance, TENANT, null, null, Set.of(), admin))
                .hasMessageContaining("empty");
        assertThatThrownBy(() -> useCase.apply(
                        instance, TENANT, new byte[OpenApiContractReader.MAX_BYTES + 1], null, Set.of(), admin))
                .hasMessageContaining("exceeds");
        assertThat(seenTag).isNull();
        assertThat(calls).isEmpty();
    }
}

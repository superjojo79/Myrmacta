package be.myrmacta.domain.connector.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ConnectorContractNotFoundException;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.contract.ContractRulesTest;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.model.ConnectorInstanceNotFoundException;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.port.out.ConnectorContractRepository;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.connector.port.out.JsonSchemaChecker;
import be.myrmacta.domain.dossier.TenantAdminGuard;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.AccessDeniedException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** TODO §158 (D-CONTRACT-OPERATIONS) : garde, type d'instance, validation avant écriture. */
class ManageConnectorContractUseCaseImplTest {

    private static final String TENANT = "tenant_dev";
    private static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");

    private final ConnectorInstanceRepository instances = mock(ConnectorInstanceRepository.class);
    private final ConnectorContractRepository contracts = mock(ConnectorContractRepository.class);
    private final JsonSchemaChecker checker = mock(JsonSchemaChecker.class);
    private final AccessContext.User admin = new AccessContext.User("admin", Set.of("TENANT_ADMIN"));
    private final AccessContext.User flow = new AccessContext.User("flow", Set.of("WORKFLOW_ADMIN"));
    private final AccessContext.User viewer = new AccessContext.User("viewer", Set.of("DOSSIER_VIEWER"));
    private final UUID instanceId = UUID.randomUUID();
    private ManageConnectorContractUseCaseImpl useCase;

    @BeforeEach
    void setUp() {
        useCase = new ManageConnectorContractUseCaseImpl(
                instances, contracts, checker, new TenantAdminGuard(), Clock.fixed(NOW, ZoneOffset.UTC));
        when(instances.findByIdAndTenantId(instanceId, TENANT))
                .thenReturn(Optional.of(new ConnectorInstanceData(instanceId, TENANT, "n", "http-rest", true, Map.of())));
    }

    @Test
    void replace_validatesThenAppendsARevisionSignedWithTheActorAndAHash() {
        ContractDraft draft = ContractRulesTest.valid();
        when(contracts.appendRevision(eq(TENANT), eq(instanceId), eq(draft), any(), eq(NOW), eq("admin")))
                .thenReturn(new ConnectorContract(instanceId, TENANT, 1, true, draft, "h".repeat(64), NOW, "admin"));

        ConnectorContract stored = useCase.replace(instanceId, TENANT, draft, admin);

        assertThat(stored.revision()).isEqualTo(1);
        verify(checker).check(draft);
        verify(contracts).appendRevision(eq(TENANT), eq(instanceId), eq(draft), org.mockito.ArgumentMatchers.matches("[0-9a-f]{64}"), eq(NOW), eq("admin"));
    }

    @Test
    void replace_refusesAnInvalidDraftWithoutWriting() {
        assertThatThrownBy(() -> useCase.replace(instanceId, TENANT, new ContractDraft(Map.of(), java.util.List.of()), admin))
                .isInstanceOf(ConnectorValidationException.class);
        verify(contracts, never()).appendRevision(any(), any(), any(), any(), any(), any());
    }

    @Test
    void replace_refusesWhatTheSchemaCheckerRefuses() {
        ContractDraft draft = ContractRulesTest.valid();
        doThrow(new ConnectorValidationException("contract: a schema cannot be compiled")).when(checker).check(draft);

        assertThatThrownBy(() -> useCase.replace(instanceId, TENANT, draft, admin))
                .hasMessageContaining("cannot be compiled");
        verify(contracts, never()).appendRevision(any(), any(), any(), any(), any(), any());
    }

    @Test
    void writes_needTenantAdmin_reads_acceptWorkflowAdmin() {
        ContractDraft draft = ContractRulesTest.valid();
        assertThatThrownBy(() -> useCase.replace(instanceId, TENANT, draft, flow)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.validate(instanceId, TENANT, draft, flow)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.get(instanceId, TENANT, viewer)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> useCase.history(instanceId, TENANT, viewer)).isInstanceOf(AccessDeniedException.class);

        when(contracts.history(TENANT, instanceId)).thenReturn(java.util.List.of());
        assertThat(useCase.history(instanceId, TENANT, flow)).isEmpty();
    }

    @Test
    void theMcpServiceAccountReadsAndWritesLikeForConnectorInstances() {
        AccessContext.User service = new AccessContext.User("agent", Set.of("API_SERVICE"));
        ContractDraft draft = ContractRulesTest.valid();
        when(contracts.history(TENANT, instanceId)).thenReturn(java.util.List.of());

        assertThat(useCase.history(instanceId, TENANT, service)).isEmpty();
        org.assertj.core.api.Assertions.assertThatCode(() -> useCase.validate(instanceId, TENANT, draft, service))
                .doesNotThrowAnyException();
    }

    @Test
    void get_withoutContract_isNotFound() {
        when(contracts.findActive(TENANT, instanceId)).thenReturn(Optional.empty());
        when(contracts.findRevision(TENANT, instanceId, 3)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.get(instanceId, TENANT, admin)).isInstanceOf(ConnectorContractNotFoundException.class);
        assertThatThrownBy(() -> useCase.getRevision(instanceId, TENANT, 3, admin))
                .isInstanceOf(ConnectorContractNotFoundException.class);
    }

    @Test
    void onlyAnExistingHttpRestInstanceCarriesAContract() {
        UUID other = UUID.randomUUID();
        when(instances.findByIdAndTenantId(other, TENANT))
                .thenReturn(Optional.of(new ConnectorInstanceData(other, TENANT, "m", "smtp", true, Map.of())));

        assertThatThrownBy(() -> useCase.get(other, TENANT, admin)).isInstanceOf(ConnectorValidationException.class);
        assertThatThrownBy(() -> useCase.get(UUID.randomUUID(), TENANT, admin))
                .isInstanceOf(ConnectorInstanceNotFoundException.class);
    }
}

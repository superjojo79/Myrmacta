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
    private final be.myrmacta.domain.connector.port.out.UiReadsReader reader = mock(be.myrmacta.domain.connector.port.out.UiReadsReader.class);
    private final be.myrmacta.domain.connector.port.out.UiReadsAudit audit = mock(be.myrmacta.domain.connector.port.out.UiReadsAudit.class);
    private final AccessContext.User admin = new AccessContext.User("admin", Set.of("TENANT_ADMIN"));
    private final AccessContext.User flow = new AccessContext.User("flow", Set.of("WORKFLOW_ADMIN"));
    private final AccessContext.User viewer = new AccessContext.User("viewer", Set.of("DOSSIER_VIEWER"));
    private final UUID instanceId = UUID.randomUUID();
    private ManageConnectorContractUseCaseImpl useCase;

    @BeforeEach
    void setUp() {
        useCase = new ManageConnectorContractUseCaseImpl(
                instances, contracts, checker, new TenantAdminGuard(), Clock.fixed(NOW, ZoneOffset.UTC), reader, audit);
        when(reader.of(any())).thenReturn(be.myrmacta.domain.connector.contract.UiReads.none());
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

    private ConnectorContract active(ContractDraft draft) {
        return new ConnectorContract(instanceId, TENANT, 1, true, draft, "a".repeat(64), NOW, "x");
    }

    private ContractDraft withPath(String path) {
        return new ContractDraft(Map.of(), java.util.List.of(new be.myrmacta.domain.connector.contract.ConnectorOperation(
                "getClient", "GET", path, null, null, null, null, null,
                Map.of("200", new be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec("application/json", Map.of("type", "object"))))));
    }

    @Test
    void replace_auditsAnExposedReadTheNewContractRedefines() {
        when(reader.of(any())).thenReturn(be.myrmacta.domain.connector.contract.UiReads.parse(Map.of("getClient", java.util.List.of("RH"))));
        when(contracts.findActive(TENANT, instanceId)).thenReturn(Optional.of(active(withPath("/c"))));
        ContractDraft next = withPath("/c/full");
        when(contracts.appendRevision(eq(TENANT), eq(instanceId), eq(next), any(), eq(NOW), eq("admin")))
                .thenReturn(new ConnectorContract(instanceId, TENANT, 2, true, next, "h".repeat(64), NOW, "admin"));

        useCase.replace(instanceId, TENANT, next, admin);

        verify(audit).exposedReadRedefined(instanceId, "getClient", "admin");
    }

    @Test
    void replace_doesNotAuditAnUnchangedOrUnexposedOperation() {
        ContractDraft same = withPath("/c");
        when(contracts.appendRevision(any(), any(), any(), any(), any(), any()))
                .thenReturn(new ConnectorContract(instanceId, TENANT, 2, true, same, "h".repeat(64), NOW, "admin"));
        when(reader.of(any())).thenReturn(be.myrmacta.domain.connector.contract.UiReads.parse(Map.of("getClient", java.util.List.of("RH"))));
        when(contracts.findActive(TENANT, instanceId)).thenReturn(Optional.of(active(same)));
        useCase.replace(instanceId, TENANT, withPath("/c"), admin);
        when(reader.of(any())).thenReturn(be.myrmacta.domain.connector.contract.UiReads.none());
        when(contracts.findActive(TENANT, instanceId)).thenReturn(Optional.of(active(same)));
        useCase.replace(instanceId, TENANT, withPath("/other"), admin);
        when(reader.of(any())).thenThrow(new IllegalArgumentException("bad marking"));
        useCase.replace(instanceId, TENANT, withPath("/other"), admin);
        verify(audit, never()).exposedReadRedefined(any(), any(), any());
    }

    @Test
    void exposedReadsRedefinedBy_listsThemForTheAdminAndIsGuarded() {
        when(reader.of(any())).thenReturn(be.myrmacta.domain.connector.contract.UiReads.parse(Map.of("getClient", java.util.List.of("RH"))));
        when(contracts.findActive(TENANT, instanceId)).thenReturn(Optional.of(active(withPath("/a"))));
        assertThat(useCase.exposedReadsRedefinedBy(instanceId, TENANT, withPath("/b"), admin)).containsExactly("getClient");
        assertThat(useCase.exposedReadsRedefinedBy(instanceId, TENANT, withPath("/a"), admin)).isEmpty();
        assertThatThrownBy(() -> useCase.exposedReadsRedefinedBy(instanceId, TENANT, withPath("/b"), viewer))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void replace_auditsAMarkedReadTheFirstContractMakesReadable() {
        when(reader.of(any())).thenReturn(be.myrmacta.domain.connector.contract.UiReads.parse(Map.of("getClient", java.util.List.of("RH"))));
        when(contracts.findActive(TENANT, instanceId)).thenReturn(Optional.empty());
        ContractDraft first = withPath("/c");
        when(contracts.appendRevision(any(), any(), any(), any(), any(), any()))
                .thenReturn(new ConnectorContract(instanceId, TENANT, 1, true, first, "h".repeat(64), NOW, "admin"));
        useCase.replace(instanceId, TENANT, first, admin);
        verify(audit).exposedReadRedefined(instanceId, "getClient", "admin");
    }
}

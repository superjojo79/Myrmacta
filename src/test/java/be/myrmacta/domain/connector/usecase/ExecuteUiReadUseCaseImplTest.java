package be.myrmacta.domain.connector.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.connector.contract.ConnectorContract;
import be.myrmacta.domain.connector.contract.ConnectorOperation;
import be.myrmacta.domain.connector.contract.ConnectorOperation.BodySpec;
import be.myrmacta.domain.connector.contract.ContractDraft;
import be.myrmacta.domain.connector.contract.SchemaViolation;
import be.myrmacta.domain.connector.contract.UiReadException;
import be.myrmacta.domain.connector.contract.UiReadException.Reason;
import be.myrmacta.domain.connector.contract.UiReads;
import be.myrmacta.domain.connector.model.ConnectorCallContext;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.in.ExecuteConnectorUseCase;
import be.myrmacta.domain.connector.port.out.ConnectorContractRepository;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.connector.port.out.JsonSchemaValidator;
import be.myrmacta.domain.connector.port.out.ResponseProjector;
import be.myrmacta.domain.connector.port.out.UiReadsReader;
import be.myrmacta.domain.user.port.in.UserGroupsUseCase;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Lecture exposée à l'interface : rôle, exposition, entrée, sortie réduite, plafonds. */
class ExecuteUiReadUseCaseImplTest {

    private static final String TENANT = "tenant_dev";
    private static final String USER = "u1";
    private static final Map<String, Object> RESPONSE_SCHEMA = Map.of("type", "object");

    private final ConnectorInstanceRepository instances = mock(ConnectorInstanceRepository.class);
    private final ConnectorContractRepository contracts = mock(ConnectorContractRepository.class);
    private final JsonSchemaValidator validator = mock(JsonSchemaValidator.class);
    private final ExecuteConnectorUseCase execute = mock(ExecuteConnectorUseCase.class);
    private final ResponseProjector projector = mock(ResponseProjector.class);
    private final UiReadsReader reader = mock(UiReadsReader.class);
    private final UserGroupsUseCase groups = mock(UserGroupsUseCase.class);
    private final UUID instanceId = UUID.randomUUID();
    private ExecuteUiReadUseCaseImpl useCase;

    @BeforeEach
    void setUp() {
        useCase = new ExecuteUiReadUseCaseImpl(instances, contracts, validator, execute, projector, reader, groups);
        instance("http-rest", true);
        when(reader.of(any())).thenReturn(UiReads.parse(Map.of("getClient", List.of("AGENTS", "CHEFS"))));
        when(groups.groupsOf(USER)).thenReturn(Set.of("AGENTS"));
        contract(operation("getClient", "GET", Map.of("200", new BodySpec("application/json", RESPONSE_SCHEMA))));
        when(validator.validate(anyString(), any(), any(), any())).thenReturn(List.of());
        when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", 200, "body", "{\"a\":1}"));
        when(projector.project(any(), any(), anyString())).thenReturn("{\"a\":1}");
    }

    private void instance(String type, boolean enabled) {
        Optional<ConnectorInstanceData> found = Optional.of(new ConnectorInstanceData(instanceId, TENANT, "n", type, enabled, Map.of("baseUrl", "https://api.example.com")));
        when(instances.findByIdAndTenantId(instanceId, TENANT)).thenReturn(found);
    }

    private void contract(ConnectorOperation... operations) {
        Optional<ConnectorContract> found = Optional.of(new ConnectorContract(
                instanceId, TENANT, 1, true, new ContractDraft(Map.of(), List.of(operations)), "a".repeat(64), Instant.now(), "t"));
        when(contracts.findActive(TENANT, instanceId)).thenReturn(found);
    }

    private static ConnectorOperation operation(String id, String method, Map<String, BodySpec> responses) {
        return new ConnectorOperation(id, method, "/clients/{id}", null,
                Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string"))),
                Map.of("type", "object", "properties", Map.of("q", Map.of("type", "string"))), null, null, responses);
    }

    private UiReadException refused(Map<String, Object> args) {
        return refused("getClient", args);
    }

    private UiReadException refused(String operationId, Map<String, Object> args) {
        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
                () -> useCase.read(TENANT, USER, instanceId, operationId, args));
        assertThat(thrown).isInstanceOf(UiReadException.class);
        return (UiReadException) thrown;
    }

    @Test
    void readsAnExposedOperationAndReturnsStatusAndProjectedBodyOnly() {
        when(execute.execute(any(), anyString(), any(), any()))
                .thenReturn(Map.of("status", 200, "body", "{\"a\":1,\"secret\":2}", "headers", Map.of("x", "y")));
        Map<String, Object> out = useCase.read(TENANT, USER, instanceId, "getClient", Map.of("pathParams", Map.of("id", "7")));
        assertThat(out).containsOnlyKeys("status", "body").containsEntry("status", 200).containsEntry("body", "{\"a\":1}");
        verify(projector).project(any(), org.mockito.ArgumentMatchers.eq(RESPONSE_SCHEMA), org.mockito.ArgumentMatchers.eq("{\"a\":1,\"secret\":2}"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void callsTheConnectorDirectlyWithMethodAndPathFromTheContract() {
        useCase.read(TENANT, USER, instanceId, "getClient", Map.of("pathParams", Map.of("id", "7"), "query", Map.of("q", "x")));
        ArgumentCaptor<Map<String, Object>> input = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<ConnectorCallContext> context = ArgumentCaptor.forClass(ConnectorCallContext.class);
        verify(execute).execute(org.mockito.ArgumentMatchers.eq(instanceId), org.mockito.ArgumentMatchers.eq(TENANT), input.capture(), context.capture());
        assertThat(input.getValue()).containsOnlyKeys("method", "path", "pathParams", "query")
                .containsEntry("method", "GET").containsEntry("path", "/clients/{id}");
        assertThat(context.getValue()).isEqualTo(ConnectorCallContext.direct());
    }

    @Test
    void anInstanceThatIsMissingDisabledOrNotHttpRestExposesNothing() {
        when(instances.findByIdAndTenantId(instanceId, TENANT)).thenReturn(Optional.empty());
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
        instance("http-rest", false);
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
        instance("sftp", true);
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
        verify(execute, never()).execute(any(), anyString(), any(), any());
    }

    @Test
    void anOperationNotMarkedIsNotExposedWhateverTheUser() {
        assertThat(refused("other", Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
        assertThat(refused(null, Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
        verify(groups, never()).groupsOf(anyString());
    }

    @Test
    void anInvalidMarkingExposesNothing() {
        when(reader.of(any())).thenThrow(new IllegalArgumentException("bad"));
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
    }

    @Test
    void aUserOutsideTheListedGroupsIsForbidden() {
        when(groups.groupsOf(USER)).thenReturn(Set.of("OTHERS"));
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.FORBIDDEN);
        when(groups.groupsOf(USER)).thenReturn(Set.of());
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.FORBIDDEN);
        verify(execute, never()).execute(any(), anyString(), any(), any());
    }

    @Test
    void anyOfTheListedGroupsIsEnough() {
        when(groups.groupsOf(USER)).thenReturn(Set.of("CHEFS", "X"));
        assertThat(useCase.read(TENANT, USER, instanceId, "getClient", Map.of())).containsEntry("status", 200);
    }

    @Test
    void aBlankOrMissingUserIsForbidden() {
        for (String user : new String[] {null, "", "  "}) {
            assertThatThrownBy(() -> useCase.read(TENANT, user, instanceId, "getClient", Map.of()))
                    .isInstanceOf(UiReadException.class).extracting(e -> ((UiReadException) e).reason()).isEqualTo(Reason.FORBIDDEN);
        }
        verify(groups, never()).groupsOf(anyString());
    }

    @Test
    void withoutActiveContractOrOperationNothingIsExposed() {
        when(contracts.findActive(TENANT, instanceId)).thenReturn(Optional.empty());
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
        contract(operation("another", "GET", Map.of("200", new BodySpec("application/json", RESPONSE_SCHEMA))));
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
    }

    @Test
    void onlyGetOperationsAreReadable() {
        for (String method : List.of("POST", "PUT", "DELETE", "PATCH")) {
            contract(operation("getClient", method, Map.of("200", new BodySpec("application/json", RESPONSE_SCHEMA))));
            assertThat(refused(Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
        }
        contract(operation("getClient", "get", Map.of("200", new BodySpec("application/json", RESPONSE_SCHEMA))));
        assertThat(useCase.read(TENANT, USER, instanceId, "getClient", Map.of())).containsEntry("status", 200);
    }

    @Test
    void anOperationWithoutA2xxResponseSchemaIsNotExposed() {
        Map<String, BodySpec> none = new LinkedHashMap<>();
        contract(operation("getClient", "GET", none));
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
        none.put("200", new BodySpec("application/json", null));
        contract(operation("getClient", "GET", none));
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
        none.put("404", new BodySpec("application/json", RESPONSE_SCHEMA));
        none.put("default", new BodySpec("application/json", RESPONSE_SCHEMA));
        contract(operation("getClient", "GET", none));
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
    }

    @Test
    void theSchemaIsChosenByTheActualStatusThenDefaultNeverAnotherStatus() {
        Map<String, Object> s202 = Map.of("type", "string");
        Map<String, BodySpec> responses = new LinkedHashMap<>();
        responses.put("200", new BodySpec("application/json", RESPONSE_SCHEMA));
        responses.put("202", new BodySpec("application/json", s202));
        contract(operation("getClient", "GET", responses));
        when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", 202, "body", "\"x\""));
        useCase.read(TENANT, USER, instanceId, "getClient", Map.of());
        verify(projector).project(any(), org.mockito.ArgumentMatchers.eq(s202), anyString());
        when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", 201, "body", "{}"));
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.UNAVAILABLE);
        responses.put("default", new BodySpec("application/json", Map.of("type", "array")));
        contract(operation("getClient", "GET", responses));
        useCase.read(TENANT, USER, instanceId, "getClient", Map.of());
        verify(projector).project(any(), org.mockito.ArgumentMatchers.eq(Map.of("type", "array")), anyString());
    }

    @Test
    void aBlankBodyIsReturnedEmptyWithoutProjection() {
        when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", 204, "body", " "));
        assertThat(useCase.read(TENANT, USER, instanceId, "getClient", Map.of())).containsEntry("status", 204).containsEntry("body", "");
        when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", 204));
        assertThat(useCase.read(TENANT, USER, instanceId, "getClient", Map.of())).containsEntry("body", "");
        verify(projector, never()).project(any(), any(), anyString());
    }

    @Test
    void keysTheContractDoesNotDeclareAreRefusedEvenWithoutAdditionalPropertiesFalse() {
        contract(new ConnectorOperation("getClient", "GET", "/c/{id}", null,
                Map.of("type", "object", "properties", Map.of("id", Map.of("type", "string"))),
                Map.of("type", "object", "properties", Map.of("page", Map.of("type", "string"))), null, null,
                Map.of("200", new BodySpec("application/json", RESPONSE_SCHEMA))));
        assertThat(refused(Map.of("query", Map.of("$filter", "x"))).reason()).isEqualTo(Reason.INVALID_INPUT);
        assertThat(refused(Map.of("query", Map.of("page", "1", "other", "x"))).reason()).isEqualTo(Reason.INVALID_INPUT);
        assertThat(refused(Map.of("pathParams", Map.of("id", "1", "x", "y"))).reason()).isEqualTo(Reason.INVALID_INPUT);
        assertThat(useCase.read(TENANT, USER, instanceId, "getClient",
                Map.of("pathParams", Map.of("id", "1"), "query", Map.of("page", "2")))).containsEntry("status", 200);
        assertThat(useCase.read(TENANT, USER, instanceId, "getClient", Map.of("query", Map.of()))).containsEntry("status", 200);
    }

    @Test
    void anOperationDeclaringNoQueryAtAllRefusesAnyQueryKey() {
        contract(new ConnectorOperation("getClient", "GET", "/c", null, null, null, null, null,
                Map.of("200", new BodySpec("application/json", RESPONSE_SCHEMA))));
        assertThat(refused(Map.of("query", Map.of("a", "b"))).reason()).isEqualTo(Reason.INVALID_INPUT);
        assertThat(refused(Map.of("pathParams", Map.of("a", "b"))).reason()).isEqualTo(Reason.INVALID_INPUT);
    }

    @Test
    void aMissingBaseUrlNeverRevealsAnythingToAUserWhoCannotReadAnyway() {
        Optional<ConnectorInstanceData> found = Optional.of(new ConnectorInstanceData(instanceId, TENANT, "n", "http-rest", true, Map.of()));
        when(instances.findByIdAndTenantId(instanceId, TENANT)).thenReturn(found);
        when(groups.groupsOf(USER)).thenReturn(Set.of("OTHERS"));
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.FORBIDDEN);
        when(reader.of(any())).thenReturn(UiReads.none());
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.NOT_EXPOSED);
    }

    @Test
    void anInstanceWithoutBaseUrlIsUnavailable() {
        Optional<ConnectorInstanceData> found = Optional.of(new ConnectorInstanceData(instanceId, TENANT, "n", "http-rest", true, Map.of("baseUrl", " ")));
        when(instances.findByIdAndTenantId(instanceId, TENANT)).thenReturn(found);
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.UNAVAILABLE);
    }

    @Test
    void onlyPathParamsAndQueryAreAcceptedAsArguments() {
        for (String key : List.of("headers", "body", "method", "path", "x")) {
            assertThat(refused(Map.of(key, Map.of("a", "b"))).reason()).isEqualTo(Reason.INVALID_INPUT);
        }
        assertThat(refused(Map.of("pathParams", "text")).reason()).isEqualTo(Reason.INVALID_INPUT);
        assertThat(refused(Map.of("query", List.of())).reason()).isEqualTo(Reason.INVALID_INPUT);
        verify(execute, never()).execute(any(), anyString(), any(), any());
    }

    @Test
    void inputViolatingTheContractIsRefusedBeforeAnyCallWithoutEchoingTheValue() {
        when(validator.validate(anyString(), any(), any(), any())).thenReturn(List.of(new SchemaViolation("$.id", "pattern")));
        UiReadException e = refused(Map.of("pathParams", Map.of("id", "secret-value")));
        assertThat(e.reason()).isEqualTo(Reason.INVALID_INPUT);
        assertThat(e.getMessage()).doesNotContain("secret-value").doesNotContain("pattern");
        verify(execute, never()).execute(any(), anyString(), any(), any());
    }

    @Test
    void anOperationWithoutInputSchemaIsNotValidatedButStillCalled() {
        contract(new ConnectorOperation("getClient", "GET", "/c", null, null, null, null, null,
                Map.of("200", new BodySpec("application/json", RESPONSE_SCHEMA))));
        useCase.read(TENANT, USER, instanceId, "getClient", null);
        verify(validator, never()).validate(anyString(), any(), any(), any());
        verify(execute).execute(any(), anyString(), any(), any());
    }

    @Test
    void theInputIsValidatedWithNoValueAsEmptyObject() {
        useCase.read(TENANT, USER, instanceId, "getClient", Map.of());
        verify(validator, org.mockito.Mockito.times(2)).validate(anyString(), any(), any(), org.mockito.ArgumentMatchers.eq(Map.of()));
    }

    @Test
    void aConnectorRejectionOfTheInputIsInvalidInputAndAnyOtherFailureIsUnavailable() {
        org.mockito.Mockito.doThrow(new IllegalArgumentException("path param has /")).when(execute).execute(any(), anyString(), any(), any());
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.INVALID_INPUT);
        org.mockito.Mockito.doThrow(new IllegalStateException("http://internal:8080 down")).when(execute).execute(any(), anyString(), any(), any());
        UiReadException e = refused(Map.of());
        assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE);
        assertThat(e.getMessage()).doesNotContain("internal");
    }

    @Test
    void aNon2xxAnswerIsUnavailableWithoutItsContent() {
        for (int status : new int[] {199, 300, 404, 500}) {
            when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", status, "body", "leak"));
            UiReadException e = refused(Map.of());
            assertThat(e.reason()).isEqualTo(Reason.UNAVAILABLE);
            assertThat(e.getMessage()).doesNotContain("leak");
        }
        when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("body", "x"));
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.UNAVAILABLE);
        for (int status : new int[] {200, 299}) {
            Map<String, BodySpec> withDefault = new LinkedHashMap<>();
            withDefault.put("200", new BodySpec("application/json", RESPONSE_SCHEMA));
            withDefault.put("default", new BodySpec("application/json", RESPONSE_SCHEMA));
            contract(operation("getClient", "GET", withDefault));
            when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", status, "body", "{}"));
            assertThat(useCase.read(TENANT, USER, instanceId, "getClient", Map.of())).containsEntry("status", status);
        }
    }

    @Test
    void theBodyCapIsExactlyOneMillionCharacters() {
        String atCap = "x".repeat(ExecuteUiReadUseCaseImpl.MAX_BODY_CHARS);
        when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", 200, "body", atCap));
        assertThat(useCase.read(TENANT, USER, instanceId, "getClient", Map.of())).containsEntry("status", 200);
        when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", 200, "body", atCap + "x"));
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.TOO_LARGE);
    }

    @Test
    void anAnswerThatCannotBeProjectedIsUnavailableOrTooLarge() {
        when(projector.project(any(), any(), anyString())).thenThrow(new IllegalArgumentException("not JSON"));
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.UNAVAILABLE);
        org.mockito.Mockito.doThrow(new be.myrmacta.domain.connector.port.out.ResponseTooComplexException("deep")).when(projector).project(any(), any(), anyString());
        assertThat(refused(Map.of()).reason()).isEqualTo(Reason.TOO_LARGE);
    }
}

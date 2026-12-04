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
import be.myrmacta.domain.connector.contract.ConnectorContractViolationException;
import be.myrmacta.domain.connector.contract.ContractRulesTest;
import be.myrmacta.domain.connector.contract.SchemaViolation;
import be.myrmacta.domain.connector.model.ConnectorCallContext;
import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.model.ConnectorValidationException;
import be.myrmacta.domain.connector.port.in.ExecuteConnectorUseCase;
import be.myrmacta.domain.connector.port.out.ConnectorContractRepository;
import be.myrmacta.domain.connector.port.out.ConnectorInstanceRepository;
import be.myrmacta.domain.connector.port.out.JsonSchemaValidator;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** TODO §158 (D-CONTRACT-EXECUTION, D-CONTRACT-MODES) : traduction d'une opération en appel, modes de validation. */
class ExecuteContractOperationUseCaseImplTest {

    private static final String TENANT = "tenant_dev";

    private final ConnectorInstanceRepository instances = mock(ConnectorInstanceRepository.class);
    private final ConnectorContractRepository contracts = mock(ConnectorContractRepository.class);
    private final JsonSchemaValidator validator = mock(JsonSchemaValidator.class);
    private final ExecuteConnectorUseCase execute = mock(ExecuteConnectorUseCase.class);
    private final UUID instanceId = UUID.randomUUID();
    private final ConnectorCallContext context = ConnectorCallContext.processWithBuiltRequest(UUID.randomUUID());
    private ExecuteContractOperationUseCaseImpl useCase;

    @BeforeEach
    void setUp() {
        useCase = new ExecuteContractOperationUseCaseImpl(instances, contracts, validator, execute);
        instance(Map.of("baseUrl", "https://api.example.com/v1"));
        when(contracts.findActive(TENANT, instanceId)).thenReturn(Optional.of(new ConnectorContract(
                instanceId, TENANT, 1, true, ContractRulesTest.valid(), "a".repeat(64), Instant.now(), "t")));
        when(validator.validate(anyString(), any(), any(), any())).thenReturn(List.of());
        when(validator.validateJsonText(anyString(), any(), any(), any())).thenReturn(List.of());
        when(execute.execute(any(), anyString(), any(), any())).thenReturn(Map.of("status", 201, "body", "{\"id\":\"1\"}"));
    }

    private void instance(Map<String, Object> config) {
        when(instances.findByIdAndTenantId(instanceId, TENANT))
                .thenReturn(Optional.of(new ConnectorInstanceData(instanceId, TENANT, "n", "http-rest", true, config)));
    }

    @SuppressWarnings("unchecked")
    @Test
    void theCallCarriesTheContractsMethodPathAndContentType_andTheResultGainsAContractReport() {
        Map<String, Object> result = useCase.execute(
                instanceId, TENANT, "createUser", Map.of("body", Map.of("name", "Ada"), "headers", Map.of("content-type", "text/plain", "X-A", "1")), context);

        ArgumentCaptor<Map<String, Object>> input = ArgumentCaptor.forClass(Map.class);
        verify(execute).execute(org.mockito.ArgumentMatchers.eq(instanceId), org.mockito.ArgumentMatchers.eq(TENANT), input.capture(), org.mockito.ArgumentMatchers.eq(context));
        assertThat(input.getValue()).containsEntry("method", "POST").containsEntry("path", "/users")
                .containsEntry("body", Map.of("name", "Ada"));
        assertThat((Map<String, Object>) input.getValue().get("headers"))
                .containsEntry("Content-Type", "application/json").containsEntry("X-A", "1").hasSize(2);
        assertThat(result).containsEntry("status", 201)
                .containsEntry("contract", Map.of("operation", "createUser", "valid", true, "violations", List.of()));
    }

    @Test
    void methodPathAndUrlCannotBeSuppliedByTheCaller() {
        for (String forbidden : List.of("method", "path", "url", "connectorInput")) {
            assertThatThrownBy(() -> useCase.execute(instanceId, TENANT, "createUser", Map.of(forbidden, "x"), context))
                    .as(forbidden)
                    .isInstanceOf(ConnectorValidationException.class)
                    .hasMessageContaining("come from the contract");
        }
        verify(execute, never()).execute(any(), anyString(), any(), any());
    }

    @Test
    void theInstanceMustHaveABaseUrl_theOperationMustExist_andOnlyAProcessCanCall() {
        assertThatThrownBy(() -> useCase.execute(instanceId, TENANT, "nope", Map.of(), context))
                .hasMessageContaining("is not declared in the contract");
        assertThatThrownBy(() -> useCase.execute(instanceId, TENANT, "createUser", Map.of(), ConnectorCallContext.process(null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> useCase.execute(instanceId, TENANT, "createUser", Map.of(), ConnectorCallContext.direct()))
                .isInstanceOf(IllegalArgumentException.class);
        instance(Map.of());
        assertThatThrownBy(() -> useCase.execute(instanceId, TENANT, "createUser", Map.of(), context))
                .hasMessageContaining("requires the instance to have a baseUrl");
    }

    @Test
    void enforceRefusesBeforeSending_warnSendsAndReports_offDoesNotValidate() {
        when(validator.validate(anyString(), any(), any(), any())).thenReturn(List.of(new SchemaViolation("$", "required (name)")));

        assertThatThrownBy(() -> useCase.execute(instanceId, TENANT, "createUser", Map.of("body", Map.of()), context))
                .isInstanceOf(ConnectorContractViolationException.class)
                .hasMessageContaining("request violation on operation createUser");
        verify(execute, never()).execute(any(), anyString(), any(), any());

        instance(Map.of("baseUrl", "https://api.example.com/v1", "contractRequestMode", "WARN"));
        @SuppressWarnings("unchecked")
        Map<String, Object> contract = (Map<String, Object>) useCase
                .execute(instanceId, TENANT, "createUser", Map.of("body", Map.of()), context).get("contract");
        assertThat(contract).containsEntry("valid", false);
        assertThat((List<Map<String, Object>>) contract.get("violations")).first()
                .satisfies(v -> assertThat(v).containsEntry("side", "request").containsEntry("rule", "required (name)"));

        instance(Map.of("baseUrl", "https://api.example.com/v1", "contractRequestMode", "OFF", "contractResponseMode", "OFF"));
        org.mockito.Mockito.clearInvocations(validator);
        assertThat(useCase.execute(instanceId, TENANT, "createUser", Map.of("body", Map.of()), context).get("contract"))
                .isEqualTo(Map.of("operation", "createUser", "valid", true, "violations", List.of()));
        org.mockito.Mockito.verifyNoInteractions(validator);
    }

    @Test
    void aBodyOnAnOperationWithoutOneIsAViolation_andAMissingBodyIsToo() {
        when(validator.validate(anyString(), any(), any(), any())).thenReturn(List.of());

        assertThatThrownBy(() -> useCase.execute(instanceId, TENANT, "getUser",
                Map.of("pathParams", Map.of("id", "1"), "body", Map.of("x", 1)), context))
                .hasMessageContaining("$.body not declared by the operation");
        assertThatThrownBy(() -> useCase.execute(instanceId, TENANT, "createUser", Map.of(), context))
                .hasMessageContaining("$.body required");
    }

    @Test
    void anEnforcedResponseViolationFailsTheActivity() {
        instance(Map.of("baseUrl", "https://api.example.com/v1", "contractResponseMode", "ENFORCE"));
        when(validator.validateJsonText(anyString(), any(), any(), any()))
                .thenReturn(List.of(new SchemaViolation("$.id", "type")));

        assertThatThrownBy(() -> useCase.execute(instanceId, TENANT, "createUser", Map.of("body", Map.of("name", "A")), context))
                .isInstanceOf(ConnectorContractViolationException.class)
                .hasMessageContaining("response violation");
    }
}

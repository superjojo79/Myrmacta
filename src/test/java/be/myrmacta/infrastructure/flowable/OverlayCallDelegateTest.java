package be.myrmacta.infrastructure.flowable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.FieldDefinition;
import be.myrmacta.domain.dossier.model.FieldType;
import be.myrmacta.domain.dossier.port.in.GetDossierUseCase;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
import be.myrmacta.domain.expression.model.ExpressionLimits;
import be.myrmacta.domain.expression.port.out.ExpressionEnginePort;
import be.myrmacta.domain.dossier.model.DossierNotFoundException;
import be.myrmacta.domain.overlay.model.OverlayDeposit;
import be.myrmacta.domain.overlay.model.OverlayFailure;
import be.myrmacta.domain.overlay.model.OverlayPieceRefusedException;
import be.myrmacta.domain.overlay.model.OverlayResult;
import be.myrmacta.domain.overlay.port.in.RetrieveOverlayPiecesUseCase;
import be.myrmacta.domain.overlay.port.out.OverlayRuntimePort;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.expression.JsonataExpressionEngine;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.flowable.bpmn.model.ExtensionAttribute;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.delegate.DelegateExecution;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

/**
 * TODO §163 (D-OVERLAY-BPMN) — brique « Appeler un overlay » : l'entrée est une expression bornée sur le contexte non sensible,
 * l'overlay et la variable de résultat sont des attributs littéraux, le résultat est du JSON borné, un échec ne montre rien de
 * l'invité.
 */
class OverlayCallDelegateTest {

    private static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
    private static final UUID DOSSIER_ID = UUID.randomUUID();

    private final ExpressionEnginePort engine = new JsonataExpressionEngine(ExpressionLimits.DEFAULTS, Clock.systemUTC());
    private final OverlayRuntimePort runtime = mock(OverlayRuntimePort.class);
    private final GetDossierUseCase getDossier = mock(GetDossierUseCase.class);
    private final DossierTypeRepository types = mock(DossierTypeRepository.class);
    private final TenantProperties tenant = new TenantProperties("tenant_dev");
    private final RetrieveOverlayPiecesUseCase pieces = mock(RetrieveOverlayPiecesUseCase.class);

    private OverlayCallDelegate delegate() {
        return new OverlayCallDelegate(runtime, engine, getDossier, types, tenant, new ObjectMapper(), pieces);
    }

    private static DelegateExecution execution(String overlayId, String input, String result, Map<String, Object> variables) {
        ServiceTask task = new ServiceTask();
        task.setId("call");
        task.setAsynchronous(true);
        attribute(task, "overlayId", overlayId);
        attribute(task, "overlayInput", input);
        attribute(task, "overlayResult", result);
        DelegateExecution execution = mock(DelegateExecution.class);
        when(execution.getCurrentFlowElement()).thenReturn(task);
        when(execution.getCurrentActivityId()).thenReturn("call");
        when(execution.getProcessInstanceId()).thenReturn("process-1");
        when(execution.getId()).thenReturn("execution-1");
        when(execution.getVariables()).thenReturn(variables);
        variables.forEach((k, v) -> when(execution.getVariable(k)).thenReturn(v));
        return execution;
    }

    private static void attribute(ServiceTask task, String name, String value) {
        if (value == null) {
            return;
        }
        ExtensionAttribute attribute = new ExtensionAttribute(name);
        attribute.setNamespace(DeployedActivityParameters.FLOWABLE_NAMESPACE);
        attribute.setValue(value);
        task.addAttribute(attribute);
    }

    private static OverlayResult result(String json) {
        return new OverlayResult(json.getBytes(StandardCharsets.UTF_8), List.of());
    }

    private void dossierWithSensitiveIban() {
        Dossier dossier = new Dossier(DOSSIER_ID, "tenant_dev", "DOS-1", "SINISTRE", "Sinistre", DossierStatus.OUVERT,
                Map.of("montant", 6000, "iban", "FR7630001007941234567890185"), null, 1L, "u", NOW, null, NOW, null, null, null);
        when(getDossier.get(any(UUID.class), any(AccessContext.class))).thenReturn(dossier);
        DossierType type = mock(DossierType.class);
        when(type.fieldDefinitions()).thenReturn(List.of(
                new FieldDefinition("montant", "Montant", FieldType.NUMBER, false, null, null, null, false),
                new FieldDefinition("iban", "IBAN", FieldType.STRING, false, null, null, null, true)));
        when(types.findByCode("tenant_dev", "SINISTRE")).thenReturn(Optional.of(type));
    }

    @Test
    void callsTheOverlayWithTheEvaluatedInputAndStoresTheResultAndItsOkFlag() {
        when(runtime.invoke(anyString(), any())).thenReturn(result("{\"ok\":true,\"score\":7}"));
        DelegateExecution execution = execution("zip-extract", "{\"n\": variables.amount * 2}", "extraction",
                new HashMap<>(Map.of("amount", 21)));

        delegate().execute(execution);

        ArgumentCaptor<byte[]> sent = ArgumentCaptor.forClass(byte[].class);
        verify(runtime).invoke(org.mockito.ArgumentMatchers.eq("zip-extract"), sent.capture());
        assertThat(new String(sent.getValue(), StandardCharsets.UTF_8)).isEqualTo("{\"n\":42}");
        verify(execution).setVariable("extraction", "{\"ok\":true,\"score\":7}");
        verify(execution).setVariable("extractionOk", Boolean.TRUE);
    }

    @Test
    void anOverlayLevelRefusalIsAResultThatARouteCanReadNotAnIncident() {
        when(runtime.invoke(anyString(), any())).thenReturn(result("{\"ok\":false,\"code\":\"ZIP_SLIP\"}"));
        DelegateExecution execution = execution("zip-extract", "{}", "extraction", new HashMap<>());

        delegate().execute(execution);

        verify(execution).setVariable("extraction", "{\"ok\":false,\"code\":\"ZIP_SLIP\"}");
        verify(execution).setVariable("extractionOk", Boolean.FALSE);
    }

    @Test
    void aResultWithoutAnOkFlagIsNotOk() {
        when(runtime.invoke(anyString(), any())).thenReturn(result("{\"ok\":\"true\"}"));
        DelegateExecution execution = execution("zip-extract", "{}", "extraction", new HashMap<>());

        delegate().execute(execution);

        verify(execution).setVariable("extractionOk", Boolean.FALSE);
    }

    @Test
    void theInputNeverCarriesASensitiveFieldEvenWhenTheExpressionAsksForItByName() {
        dossierWithSensitiveIban();
        when(runtime.invoke(anyString(), any())).thenReturn(result("{\"ok\":true}"));
        DelegateExecution execution = execution("zip-extract", "{\"montant\": dossier.fields.montant, \"iban\": dossier.fields.iban}",
                "extraction", new HashMap<>(Map.of("dossierId", DOSSIER_ID.toString())));

        delegate().execute(execution);

        ArgumentCaptor<byte[]> sent = ArgumentCaptor.forClass(byte[].class);
        verify(runtime).invoke(anyString(), sent.capture());
        String json = new String(sent.getValue(), StandardCharsets.UTF_8);
        assertThat(json).contains("6000").doesNotContain("FR76").doesNotContain("iban");
    }

    @Test
    void anInputThatProducesNoValueFailsBeforeAnyCall() {
        DelegateExecution execution = execution("zip-extract", "variables.absent", "extraction", new HashMap<>());

        assertThatThrownBy(() -> delegate().execute(execution)).isInstanceOf(IllegalStateException.class).hasMessageContaining("produced no value");
        verify(runtime, never()).invoke(anyString(), any());
        verify(execution, never()).setVariable(any(), any());
    }

    @Test
    void theThreeAttributesAreLiteralAndRequired() {
        for (DelegateExecution incomplete : List.of(
                execution(null, "{}", "extraction", new HashMap<>()),
                execution("zip-extract", null, "extraction", new HashMap<>()),
                execution("zip-extract", "{}", null, new HashMap<>()))) {
            assertThatThrownBy(() -> delegate().execute(incomplete)).isInstanceOf(IllegalStateException.class).hasMessageContaining("overlayCallTask");
        }
        verify(runtime, never()).invoke(anyString(), any());
    }

    /** Un BPMN déployé sans le contrôle du parseur n'appelle jamais un overlay dans la transaction d'une complétion de tâche. */
    @Test
    void theStepMustBeAnAsynchronousSingleServiceTask() {
        DelegateExecution sync = execution("zip-extract", "{}", "extraction", new HashMap<>());
        ((ServiceTask) sync.getCurrentFlowElement()).setAsynchronous(false);
        assertThatThrownBy(() -> delegate().execute(sync)).isInstanceOf(IllegalStateException.class).hasMessageContaining("asynchronous");

        DelegateExecution loop = execution("zip-extract", "{}", "extraction", new HashMap<>());
        org.flowable.bpmn.model.MultiInstanceLoopCharacteristics characteristics = new org.flowable.bpmn.model.MultiInstanceLoopCharacteristics();
        characteristics.setLoopCardinality("2");
        ((ServiceTask) loop.getCurrentFlowElement()).setLoopCharacteristics(characteristics);
        assertThatThrownBy(() -> delegate().execute(loop)).isInstanceOf(IllegalStateException.class).hasMessageContaining("multi-instance");
        verify(runtime, never()).invoke(anyString(), any());
    }

    @Test
    void aProcessVariableNamedLikeTheAttributeNeverChoosesTheOverlay() {
        // overlayId absent du BPMN mais présent comme variable (posée par un utilisateur) : refusé, jamais utilisé
        DelegateExecution execution = execution(null, "{}", "extraction", new HashMap<>(Map.of("overlayId", "other")));

        assertThatThrownBy(() -> delegate().execute(execution)).isInstanceOf(IllegalStateException.class);
        verify(runtime, never()).invoke(anyString(), any());
    }

    @Test
    void revalidatesTheShapeAtExecutionNotOnlyAtDeployment() {
        for (String badOverlay : List.of("../x", "Zip", "a", "x".repeat(65), "a b")) {
            DelegateExecution execution = execution(badOverlay, "{}", "extraction", new HashMap<>());
            assertThatThrownBy(() -> delegate().execute(execution)).as(badOverlay).isInstanceOf(RuntimeException.class);
        }
        for (String reserved : List.of("dossierId", "connectorResult", "nrOfInstances", "1x", "bad name")) {
            DelegateExecution execution = execution("zip-extract", "{}", reserved, new HashMap<>());
            assertThatThrownBy(() -> delegate().execute(execution)).as(reserved).isInstanceOf(RuntimeException.class);
        }
        verify(runtime, never()).invoke(anyString(), any());
    }

    @Test
    void anOverlayFailureBecomesAnIncidentWithItsCodeAndNothingElse() {
        when(runtime.invoke(anyString(), any())).thenThrow(new OverlayFailure(OverlayFailure.Code.TIMEOUT));
        DelegateExecution execution = execution("zip-extract", "{}", "extraction", new HashMap<>());

        assertThatThrownBy(() -> delegate().execute(execution)).isInstanceOf(FlowableException.class)
                .hasMessageContaining("call").hasMessageContaining("zip-extract").hasMessageContaining("TIMEOUT");
        verify(execution, never()).setVariable(any(), any());
    }

    @Test
    void aBusyOverlayIsAnIncidentThatTheJobExecutorRetries() {
        when(runtime.invoke(anyString(), any())).thenThrow(new OverlayFailure(OverlayFailure.Code.BUSY));
        DelegateExecution execution = execution("zip-extract", "{}", "extraction", new HashMap<>());

        assertThatThrownBy(() -> delegate().execute(execution)).isInstanceOf(FlowableException.class).hasMessageContaining("BUSY");
    }

    @Test
    void retrievesDepositedPiecesIntoTheDossierWhenTheResultIsOk() {
        dossierWithSensitiveIban();
        OverlayDeposit first = new OverlayDeposit("text/note.txt", "bonjour".getBytes(StandardCharsets.UTF_8));
        OverlayDeposit second = new OverlayDeposit("data.json", "{}".getBytes(StandardCharsets.UTF_8));
        when(runtime.invoke(anyString(), any())).thenReturn(new OverlayResult(
                "{\"ok\":true}".getBytes(StandardCharsets.UTF_8), List.of(first, second)));
        DelegateExecution execution = execution("zip-extract", "{}", "extraction",
                new HashMap<>(Map.of("dossierId", DOSSIER_ID.toString())));

        delegate().execute(execution);

        ArgumentCaptor<RetrieveOverlayPiecesUseCase.RetrieveCommand> command =
                ArgumentCaptor.forClass(RetrieveOverlayPiecesUseCase.RetrieveCommand.class);
        verify(pieces).retrieve(command.capture());
        assertThat(command.getValue().dossierId()).isEqualTo(DOSSIER_ID);
        assertThat(command.getValue().processInstanceId()).isEqualTo("process-1");
        assertThat(command.getValue().executionId()).isEqualTo("execution-1");
        assertThat(command.getValue().activityId()).isEqualTo("call");
        assertThat(command.getValue().overlayId()).isEqualTo("zip-extract");
        assertThat(command.getValue().deposits()).containsExactly(first, second);
        verify(execution).setVariable("extraction", "{\"ok\":true}");
        verify(execution).setVariable("extractionOk", Boolean.TRUE);
    }

    @Test
    void aResultThatIsNotOkDiscardsTheTransitAreaWithoutTouchingTheDossier() {
        dossierWithSensitiveIban();
        when(runtime.invoke(anyString(), any())).thenReturn(new OverlayResult(
                "{\"ok\":false,\"code\":\"ZIP_SLIP\"}".getBytes(StandardCharsets.UTF_8),
                List.of(new OverlayDeposit("out/a.txt", new byte[] {1}))));
        DelegateExecution execution = execution("zip-extract", "{}", "extraction",
                new HashMap<>(Map.of("dossierId", DOSSIER_ID.toString())));

        delegate().execute(execution);

        verify(pieces, never()).retrieve(any());
        verify(execution).setVariable("extraction", "{\"ok\":false,\"code\":\"ZIP_SLIP\"}");
        verify(execution).setVariable("extractionOk", Boolean.FALSE);
    }

    @Test
    void anOkFlagThatIsNotTheBooleanTrueDiscardsDeposits() {
        dossierWithSensitiveIban();
        when(runtime.invoke(anyString(), any())).thenReturn(new OverlayResult(
                "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8),
                List.of(new OverlayDeposit("out/a.txt", new byte[] {1}))));
        DelegateExecution execution = execution("zip-extract", "{}", "extraction",
                new HashMap<>(Map.of("dossierId", DOSSIER_ID.toString())));

        delegate().execute(execution);

        verify(pieces, never()).retrieve(any());
        verify(execution).setVariable("extractionOk", Boolean.FALSE);
    }

    @Test
    void depositsWithAnOkResultNeedTheDossierVariable() {
        dossierWithSensitiveIban();
        when(runtime.invoke(anyString(), any())).thenReturn(new OverlayResult(
                "{\"ok\":true}".getBytes(StandardCharsets.UTF_8),
                List.of(new OverlayDeposit("out/a.txt", new byte[] {1}))));
        DelegateExecution execution = execution("zip-extract", "{}", "extraction", new HashMap<>());

        assertThatThrownBy(() -> delegate().execute(execution)).isInstanceOf(FlowableException.class)
                .hasMessageContaining("call").hasMessageContaining("zip-extract").hasMessageContaining("DOSSIER_UNAVAILABLE");
        verify(pieces, never()).retrieve(any());
        verify(execution, never()).setVariable(any(), any());
    }

    @Test
    void aMalformedDossierVariableIsRejectedWithTheFixedIncidentBeforeAnyCall() {
        DelegateExecution execution = execution("zip-extract", "{}", "extraction",
                new HashMap<>(Map.of("dossierId", "not-a-uuid")));

        assertThatThrownBy(() -> delegate().execute(execution)).isInstanceOf(FlowableException.class)
                .hasMessage("call: overlay zip-extract failed: DOSSIER_UNAVAILABLE")
                .hasMessageNotContaining("not-a-uuid");
        verify(getDossier, never()).get(any(), any());
        verify(runtime, never()).invoke(anyString(), any());
        verify(pieces, never()).retrieve(any());
        verify(execution, never()).setVariable(any(), any());
    }

    @Test
    void anUnknownDossierVariableIsRejectedWithTheFixedIncidentBeforeAnyCall() {
        when(getDossier.get(org.mockito.ArgumentMatchers.eq(DOSSIER_ID), any(AccessContext.class)))
                .thenThrow(new DossierNotFoundException("Dossier not found"));
        DelegateExecution execution = execution("zip-extract", "{}", "extraction",
                new HashMap<>(Map.of("dossierId", DOSSIER_ID.toString())));

        assertThatThrownBy(() -> delegate().execute(execution)).isInstanceOf(FlowableException.class)
                .hasMessage("call: overlay zip-extract failed: DOSSIER_UNAVAILABLE")
                .hasMessageNotContaining(DOSSIER_ID.toString());
        verify(runtime, never()).invoke(anyString(), any());
        verify(pieces, never()).retrieve(any());
        verify(execution, never()).setVariable(any(), any());
    }

    @Test
    void aRefusedPieceIsAnIncidentWithTheFixedDepositRefusedCode() {
        dossierWithSensitiveIban();
        when(runtime.invoke(anyString(), any())).thenReturn(new OverlayResult(
                "{\"ok\":true}".getBytes(StandardCharsets.UTF_8),
                List.of(new OverlayDeposit("out/a.bin", new byte[] {1}))));
        org.mockito.Mockito.doThrow(new OverlayPieceRefusedException(OverlayPieceRefusedException.Code.UNSUPPORTED_TYPE))
                .when(pieces).retrieve(any());
        DelegateExecution execution = execution("zip-extract", "{}", "extraction",
                new HashMap<>(Map.of("dossierId", DOSSIER_ID.toString())));

        assertThatThrownBy(() -> delegate().execute(execution)).isInstanceOf(FlowableException.class)
                .hasMessage("call: overlay zip-extract failed: DEPOSIT_REFUSED");
        verify(execution, never()).setVariable(any(), any());
    }

    @Test
    void aMissingDossierIsAnIncidentWithDossierUnavailable() {
        dossierWithSensitiveIban();
        when(runtime.invoke(anyString(), any())).thenReturn(new OverlayResult(
                "{\"ok\":true}".getBytes(StandardCharsets.UTF_8),
                List.of(new OverlayDeposit("out/a.txt", new byte[] {1}))));
        org.mockito.Mockito.doThrow(new DossierNotFoundException("Dossier not found"))
                .when(pieces).retrieve(any());
        DelegateExecution execution = execution("zip-extract", "{}", "extraction",
                new HashMap<>(Map.of("dossierId", DOSSIER_ID.toString())));

        assertThatThrownBy(() -> delegate().execute(execution)).isInstanceOf(FlowableException.class)
                .hasMessage("call: overlay zip-extract failed: DOSSIER_UNAVAILABLE");
        verify(execution, never()).setVariable(any(), any());
    }

    @Test
    void aStorageOrWriteFailureIsARetryableIncidentThatLeaksNothing() {
        dossierWithSensitiveIban();
        when(runtime.invoke(anyString(), any())).thenReturn(new OverlayResult(
                "{\"ok\":true}".getBytes(StandardCharsets.UTF_8),
                List.of(new OverlayDeposit("out/secret.txt", "SECRET-PIECE".getBytes(StandardCharsets.UTF_8)))));
        org.mockito.Mockito.doThrow(new IllegalStateException("disque SECRET-ERREUR"))
                .when(pieces).retrieve(any());
        DelegateExecution execution = execution("zip-extract", "{}", "extraction",
                new HashMap<>(Map.of("dossierId", DOSSIER_ID.toString())));

        assertThatThrownBy(() -> delegate().execute(execution)).isInstanceOf(FlowableException.class)
                .hasMessage("call: overlay zip-extract failed: PIECES_NOT_STORED");
        verify(execution, never()).setVariable(any(), any());
    }

    @Test
    void anOverlayFailureOrInvalidResultNeverCallsThePieceRetrieval() {
        dossierWithSensitiveIban();
        org.mockito.Mockito.doThrow(new OverlayFailure(OverlayFailure.Code.TIMEOUT))
                .when(runtime).invoke(anyString(), any());
        assertThatThrownBy(() -> delegate().execute(execution("zip-extract", "{}", "extraction",
                new HashMap<>(Map.of("dossierId", DOSSIER_ID.toString())))))
                .isInstanceOf(FlowableException.class);
        org.mockito.Mockito.doReturn(new OverlayResult(
                "not json".getBytes(StandardCharsets.UTF_8), List.of(new OverlayDeposit("out/a.txt", new byte[] {1}))))
                .when(runtime).invoke(anyString(), any());
        assertThatThrownBy(() -> delegate().execute(execution("zip-extract", "{}", "extraction",
                new HashMap<>(Map.of("dossierId", DOSSIER_ID.toString())))))
                .isInstanceOf(FlowableException.class).hasMessageContaining("RESULT_INVALID");

        verify(pieces, never()).retrieve(any());
    }

    @Test
    void refusesAResultThatIsNotAJsonObjectOrIsTooLargeForAProcessVariable() {
        for (String bad : List.of("not json", "[1,2]", "42", "null", "\"s\"", "{\"a\":1,\"a\":2}", "{\"ok\":true} trailing", "")) {
            when(runtime.invoke(anyString(), any())).thenReturn(result(bad));
            DelegateExecution execution = execution("zip-extract", "{}", "extraction", new HashMap<>());
            assertThatThrownBy(() -> delegate().execute(execution)).as(bad).isInstanceOf(FlowableException.class).hasMessageContaining("RESULT_INVALID");
            verify(execution, never()).setVariable(any(), any());
        }
        String atLimit = "{\"ok\":true,\"x\":\"" + "y".repeat(OverlayCallDelegate.MAX_RESULT_BYTES - 20) + "\"}";
        assertThat(atLimit.length()).isLessThanOrEqualTo(OverlayCallDelegate.MAX_RESULT_BYTES);
        when(runtime.invoke(anyString(), any())).thenReturn(result(atLimit));
        delegate().execute(execution("zip-extract", "{}", "extraction", new HashMap<>()));
        String over = "{\"ok\":true,\"x\":\"" + "y".repeat(OverlayCallDelegate.MAX_RESULT_BYTES) + "\"}";
        when(runtime.invoke(anyString(), any())).thenReturn(result(over));
        assertThatThrownBy(() -> delegate().execute(execution("zip-extract", "{}", "extraction", new HashMap<>())))
                .isInstanceOf(FlowableException.class).hasMessageContaining("RESULT_INVALID");
    }

    @Test
    void neverWritesTheInputOrTheResultInTheFailureMessage() {
        when(runtime.invoke(anyString(), any())).thenReturn(result("SECRET-PAYLOAD not json"));
        DelegateExecution execution = execution("zip-extract", "{\"k\": \"SECRET-INPUT\"}", "extraction", new HashMap<>());

        assertThatThrownBy(() -> delegate().execute(execution)).satisfies(e -> assertThat(String.valueOf(e.getMessage()))
                .doesNotContain("SECRET-PAYLOAD").doesNotContain("SECRET-INPUT"));
    }
}

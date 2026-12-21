package be.myrmacta.infrastructure.flowable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.port.out.OverlayRuntimePort;
import be.myrmacta.domain.workflow.port.out.BpmnParserPort;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.overlay.ChicoryOverlayRuntime;
import be.myrmacta.infrastructure.overlay.VerifiedOverlay;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import org.flowable.engine.HistoryService;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * TODO §163 (D-OVERLAY-BPMN) — la brique « Appeler un overlay » sur le vrai moteur et un vrai module WebAssembly (le
 * {@code probe} de test, qui rend son entrée JSON telle quelle) : l'appel passe par un job, la passerelle lit
 * {@code <résultat>Ok}, un échec de l'overlay devient un incident rejouable.
 */
@SpringBootTest(properties = "flowable.async-executor-activate=false")
@Import({OidcClientTestConfiguration.class, OverlayCallIT.ProbeOverlay.class})
class OverlayCallIT {

    private static final String KEY = "overlayCallSmoke";

    /** Remplace le runtime vide (overlays désactivés) par un runtime qui porte le probe, sans paquet signé sur disque. */
    @TestConfiguration(proxyBeanMethods = false)
    static class ProbeOverlay {
        @Bean
        @Primary
        OverlayRuntimePort probeRuntime() {
            byte[] wasm = wasm();
            ChicoryOverlayRuntime runtime = new ChicoryOverlayRuntime(2, 1);
            runtime.load(new VerifiedOverlay(new OverlayManifest("probe", "1.0.0", 1, "test", sha256(wasm), "", OverlayLimits.DEFAULTS), wasm));
            return runtime;
        }

        private static byte[] wasm() {
            try (InputStream in = OverlayCallIT.class.getResourceAsStream("/overlay/probe.wasm")) {
                return in.readAllBytes();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        private static String sha256(byte[] data) {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
            } catch (java.security.GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static String process(String overlayId, String input) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                             targetNamespace="http://myrmacta/test">
                  <process id="%s" isExecutable="true">
                    <startEvent id="start"/>
                    <sequenceFlow sourceRef="start" targetRef="call"/>
                    <serviceTask id="call" flowable:async="true" flowable:delegateExpression="${overlayCallTask}"
                                 flowable:overlayId="%s" flowable:overlayInput="%s" flowable:overlayResult="extraction"/>
                    <sequenceFlow sourceRef="call" targetRef="route"/>
                    <exclusiveGateway id="route" default="refused"/>
                    <sequenceFlow id="accepted" sourceRef="route" targetRef="review">
                      <conditionExpression xsi:type="tFormalExpression"
                          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">${extractionOk == true}</conditionExpression>
                    </sequenceFlow>
                    <sequenceFlow id="refused" sourceRef="route" targetRef="end"/>
                    <userTask id="review" name="Revue"/>
                    <sequenceFlow sourceRef="review" targetRef="end"/>
                    <endEvent id="end"/>
                  </process>
                </definitions>
                """.formatted(KEY, overlayId, input);
    }

    @Autowired
    private RepositoryService repositoryService;

    @Autowired
    private RuntimeService runtimeService;

    @Autowired
    private ManagementService managementService;

    @Autowired
    private HistoryService historyService;

    @Autowired
    private TenantProperties tenantProperties;

    @Autowired
    private BpmnParserPort parser;

    private String deploymentId;

    @BeforeEach
    void noDeployment() {
        deploymentId = null;
    }

    @AfterEach
    void undeploy() {
        if (deploymentId != null) {
            repositoryService.deleteDeployment(deploymentId, true);
        }
    }

    private void deploy(String overlayId, String input) {
        byte[] xml = process(overlayId, input).getBytes(StandardCharsets.UTF_8);
        parser.extractProcessDefinitionKey(xml); // la même validation que le déploiement réel
        deploymentId = repositoryService.createDeployment().tenantId(tenantProperties.id()).addBytes(KEY + ".bpmn20.xml", xml).deploy().getId();
    }

    private ProcessInstance start(Map<String, Object> variables) {
        return runtimeService.startProcessInstanceByKeyAndTenantId(KEY, "overlay-" + UUID.randomUUID(), variables, tenantProperties.id());
    }

    private void runJob(ProcessInstance instance) {
        managementService.executeJob(managementService.createJobQuery().processInstanceId(instance.getId()).singleResult().getId());
    }

    @Test
    void theCallWaitsForItsJobThenAGatewayRoutesOnTheOkVariable() {
        deploy("probe", "{&quot;ok&quot;: variables.amount &gt; 1000, &quot;amount&quot;: variables.amount}");

        ProcessInstance accepted = start(Map.of("amount", 5000));
        assertThat(runtimeService.getVariable(accepted.getId(), "extraction")).as("not before its job").isNull();
        runJob(accepted);
        assertThat(runtimeService.getVariable(accepted.getId(), "extractionOk")).isEqualTo(Boolean.TRUE);
        assertThat(String.valueOf(runtimeService.getVariable(accepted.getId(), "extraction"))).isEqualTo("{\"ok\":true,\"amount\":5000}");
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(accepted.getId()).count()).isOne(); // attend la revue

        ProcessInstance refused = start(Map.of("amount", 10));
        runJob(refused);
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(refused.getId()).count()).isZero(); // fin directe
        assertThat(historyService.createHistoricVariableInstanceQuery().processInstanceId(refused.getId()).variableName("extractionOk")
                .singleResult().getValue()).isEqualTo(Boolean.FALSE);
    }

    @Test
    void aProcessVariableNamedLikeTheAttributesNeverChoosesTheOverlayOrItsInput() {
        deploy("probe", "{&quot;ok&quot;: true}");

        ProcessInstance p = start(Map.of("overlayId", "other", "overlayInput", "{\"ok\":false}", "overlayResult", "amount"));
        runJob(p);

        assertThat(runtimeService.getVariable(p.getId(), "extractionOk")).isEqualTo(Boolean.TRUE);
    }

    @Test
    void anUnknownOverlayIsAnIncidentOfTheJobNotAFailureOfTheStart() {
        deploy("absent-overlay", "{&quot;ok&quot;: true}");

        ProcessInstance p = start(Map.of());
        assertThatThrownBy(() -> runJob(p)).hasMessageContaining("NOT_LOADED");
        assertThat(runtimeService.getVariable(p.getId(), "extraction")).isNull();
    }
}

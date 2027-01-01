package be.myrmacta.infrastructure.flowable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.document.model.DocumentStorageException;
import be.myrmacta.domain.document.port.out.DocumentStoragePort;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierElement;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.model.DossierType;
import be.myrmacta.domain.dossier.model.ElementType;
import be.myrmacta.domain.dossier.port.out.DossierElementRepository;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierTypeRepository;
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
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * TODO §200 (D-OVERLAY-PIECES) — reprise des pièces sur le vrai moteur Flowable, le stockage et la base, avec le module
 * WebAssembly de test {@code deposit.wasm} : deux pièces déposées par un appel réussi deviennent des ATTACHMENT du
 * dossier ; si l'étape suivante échoue, la transaction est annulée et les objets stockés sont purgés, puis le rejeu du
 * job ajoute exactement les deux pièces, sans doublon ni objet orphelin.
 */
@SpringBootTest(properties = "flowable.async-executor-activate=false")
@Import({OidcClientTestConfiguration.class, OverlayDepositRetrievalIT.DepositSupport.class})
class OverlayDepositRetrievalIT {

    private static final String KEY = "overlayDepositIT";
    private static final String OVERLAY = "deposit";

    /** Runtime qui porte {@code deposit.wasm} et stockage réel observé. */
    @TestConfiguration(proxyBeanMethods = false)
    static class DepositSupport {

        @Bean
        @Primary
        OverlayRuntimePort depositRuntime() {
            byte[] wasm = wasm();
            ChicoryOverlayRuntime runtime = new ChicoryOverlayRuntime(2, 1);
            runtime.load(new VerifiedOverlay(
                    new OverlayManifest(OVERLAY, "1.0.0", 1, "test", sha256(wasm), "", OverlayLimits.DEFAULTS), wasm));
            return runtime;
        }

        @Bean
        @Primary
        RecordingStorage recordingStorage(@Qualifier("filesystemDocumentStoragePort") DocumentStoragePort delegate) {
            return new RecordingStorage(delegate);
        }

        private static byte[] wasm() {
            try (InputStream in = OverlayDepositRetrievalIT.class.getResourceAsStream("/overlay/deposit.wasm")) {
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

    /** Décorateur du stockage réel : garde les références écrites pour vérifier qu'un rollback les efface. */
    static final class RecordingStorage implements DocumentStoragePort {

        private final DocumentStoragePort delegate;
        private final List<String> refs = new CopyOnWriteArrayList<>();

        RecordingStorage(DocumentStoragePort delegate) {
            this.delegate = delegate;
        }

        @Override
        public String store(String tenantId, String contentType, byte[] content) throws DocumentStorageException {
            String ref = delegate.store(tenantId, contentType, content);
            refs.add(ref);
            return ref;
        }

        @Override
        public byte[] retrieve(String tenantId, String storageRef) throws DocumentStorageException {
            return delegate.retrieve(tenantId, storageRef);
        }

        @Override
        public boolean exists(String tenantId, String storageRef) {
            return delegate.exists(tenantId, storageRef);
        }

        @Override
        public void delete(String tenantId, String storageRef) throws DocumentStorageException {
            delegate.delete(tenantId, storageRef);
        }

        List<String> refs() {
            return List.copyOf(refs);
        }

        void clear() {
            refs.clear();
        }
    }

    @Autowired
    private RepositoryService repositoryService;

    @Autowired
    private RuntimeService runtimeService;

    @Autowired
    private ManagementService managementService;

    @Autowired
    private BpmnParserPort parser;

    @Autowired
    private TenantProperties tenantProperties;

    @Autowired
    private DossierRepository dossiers;

    @Autowired
    private DossierTypeRepository types;

    @Autowired
    private DossierElementRepository elements;

    @Autowired
    private RecordingStorage storage;

    private String deploymentId;

    @BeforeEach
    void reset() {
        deploymentId = null;
        storage.clear();
    }

    @AfterEach
    void undeployAndCleanStorage() {
        if (deploymentId != null) {
            repositoryService.deleteDeployment(deploymentId, true);
            deploymentId = null;
        }
        for (String ref : storage.refs()) {
            storage.delete(tenantProperties.id(), ref);
        }
        storage.clear();
    }

    private void deploy(boolean failAfterOverlayOnce) {
        String after = failAfterOverlayOnce
                ? """
                  <sequenceFlow sourceRef="call" targetRef="after"/>
                  <exclusiveGateway id="after" default="failFlow"/>
                  <sequenceFlow id="okFlow" sourceRef="after" targetRef="end">
                    <conditionExpression>${go == 'yes'}</conditionExpression>
                  </sequenceFlow>
                  <sequenceFlow id="failFlow" sourceRef="after" targetRef="afterFail"/>
                  <serviceTask id="afterFail" flowable:delegateExpression="${attachGeneratedDocumentTask}"/>
                  <sequenceFlow sourceRef="afterFail" targetRef="end"/>
                  """
                : """
                  <sequenceFlow sourceRef="call" targetRef="end"/>
                  """;
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                             targetNamespace="http://myrmacta/test">
                  <process id="%s" isExecutable="true">
                    <startEvent id="start"/>
                    <sequenceFlow sourceRef="start" targetRef="call"/>
                    <serviceTask id="call" flowable:async="true" flowable:delegateExpression="${overlayCallTask}"
                                 flowable:overlayId="%s" flowable:overlayInput="{}" flowable:overlayResult="extraction"/>
                    %s
                    <endEvent id="end"/>
                  </process>
                </definitions>
                """.formatted(KEY, OVERLAY, after);
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        parser.extractProcessDefinitionKey(bytes);
        deploymentId = repositoryService.createDeployment()
                .tenantId(tenantProperties.id())
                .addBytes(KEY + ".bpmn20.xml", bytes)
                .deploy()
                .getId();
    }

    /** Dossier ouvert d'un type déclaré : sans définition de type, le contexte d'expression échoue fermé. */
    private Dossier dossier() {
        String tenantId = tenantProperties.id();
        String typeCode = "OVD_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
        types.save(DossierType.inherit(UUID.randomUUID(), tenantId, typeCode, "Type overlay", "wf-" + typeCode, true, false, List.of()));
        UUID id = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-31T10:00:00Z");
        return dossiers.save(new Dossier(id, tenantId, "DOS-" + id.toString().substring(0, 8), typeCode,
                "Dossier overlay", DossierStatus.OUVERT, Map.of(), null, 1L, "test", now, null, now, null, null, null));
    }

    private ProcessInstance start(Map<String, Object> variables) {
        return runtimeService.startProcessInstanceByKeyAndTenantId(
                KEY, "overlay-deposit-" + UUID.randomUUID(), variables, tenantProperties.id());
    }

    private void runJob(ProcessInstance instance) {
        managementService.executeJob(managementService.createJobQuery()
                .processInstanceId(instance.getId())
                .singleResult()
                .getId());
    }

    @Test
    void anOkOverlayDepositsItsPiecesAsAttachmentsOfTheDossier() {
        deploy(false);
        Dossier dossier = dossier();
        ProcessInstance instance = start(Map.of("dossierId", dossier.id().toString()));

        runJob(instance);

        List<DossierElement> added = elements.findByDossierIdOrderByAddedAtAsc(dossier.id());
        assertThat(added).extracting(DossierElement::label).containsExactly("text/note.txt", "data.json");
        assertThat(added).allSatisfy(element -> {
            assertThat(element.type()).isEqualTo(ElementType.ATTACHMENT);
            assertThat(element.tenantId()).isEqualTo(tenantProperties.id());
            assertThat(element.addedBy()).isEqualTo("system");
            assertThat(element.workflowStepId()).isEqualTo("call");
            assertThat(element.storageRef()).startsWith(tenantProperties.id() + "/");
            assertThat(element.metadata()).containsEntry("overlayId", OVERLAY).doesNotContainKey("pieceKey");
        });
        DossierElement note = added.getFirst();
        assertThat(note.metadata())
                .containsEntry("filename", "note.txt")
                .containsEntry("contentType", "text/plain")
                .containsEntry("overlayActivity", "call")
                .containsEntry("overlayDeposit", "text/note.txt")
                .containsEntry("sha256", sha256Hex("bonjour".getBytes(StandardCharsets.UTF_8)));
        assertThat(((Number) note.metadata().get("sizeBytes")).longValue()).isEqualTo(7L);
        assertThat(storage.retrieve(tenantProperties.id(), note.storageRef()))
                .isEqualTo("bonjour".getBytes(StandardCharsets.UTF_8));
        DossierElement data = added.get(1);
        assertThat(data.metadata())
                .containsEntry("filename", "data.json")
                .containsEntry("contentType", "application/json")
                .containsEntry("sha256", sha256Hex("{\"ok\":true}".getBytes(StandardCharsets.UTF_8)));
        assertThat(((Number) data.metadata().get("sizeBytes")).longValue()).isEqualTo(11L);
        assertThat(storage.retrieve(tenantProperties.id(), data.storageRef()))
                .isEqualTo("{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(instance.getId()).count()).isZero();
    }

    @Test
    void aFailedLaterStepRollsEverythingBackAndTheRetriedJobAddsExactlyTheTwoPieces() {
        deploy(true);
        Dossier dossier = dossier();
        ProcessInstance instance = start(Map.of("dossierId", dossier.id().toString()));

        assertThatThrownBy(() -> runJob(instance)).isInstanceOf(FlowableException.class)
                .hasStackTraceContaining("Cannot resolve identifier 'go'");
        assertThat(elements.findByDossierIdOrderByAddedAtAsc(dossier.id())).isEmpty();
        List<String> firstAttemptRefs = storage.refs();
        assertThat(firstAttemptRefs).hasSize(2);
        assertThat(firstAttemptRefs).allSatisfy(ref -> assertThat(storage.exists(tenantProperties.id(), ref)).isFalse());
        assertThat(managementService.createJobQuery().processInstanceId(instance.getId()).count()).isZero();
        Job retry = managementService.createTimerJobQuery().processInstanceId(instance.getId()).singleResult();
        assertThat(retry).isNotNull();

        runtimeService.setVariable(instance.getId(), "go", "yes");
        managementService.moveTimerToExecutableJob(retry.getId());
        managementService.executeJob(retry.getId());

        List<DossierElement> added = elements.findByDossierIdOrderByAddedAtAsc(dossier.id());
        assertThat(added).hasSize(2);
        assertThat(added).extracting(DossierElement::label).containsExactly("text/note.txt", "data.json");
        assertThat(added).extracting(DossierElement::storageRef).doesNotContainAnyElementsOf(firstAttemptRefs);
        assertThat(added).allSatisfy(element -> assertThat(storage.exists(tenantProperties.id(), element.storageRef())).isTrue());
        assertThat(storage.refs()).hasSize(4);
        assertThat(storage.refs().get(0)).isEqualTo(firstAttemptRefs.get(0));
        assertThat(storage.refs().get(1)).isEqualTo(firstAttemptRefs.get(1));
        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(instance.getId()).count()).isZero();
    }

    @Test
    void depositsWithoutADossierVariableAreAnIncidentAndWriteNothing() {
        deploy(false);
        ProcessInstance instance = start(Map.of());

        assertThatThrownBy(() -> runJob(instance)).isInstanceOf(FlowableException.class)
                .hasMessageContaining("DOSSIER_UNAVAILABLE");
        assertThat(storage.refs()).isEmpty();
        assertThat(managementService.createJobQuery().processInstanceId(instance.getId()).count()).isZero();
        assertThat(managementService.createTimerJobQuery().processInstanceId(instance.getId()).count()).isOne();
    }

    @Test
    void aMalformedDossierVariableIsAnIncidentWithTheFixedMessageAndWritesNothing() {
        deploy(false);
        ProcessInstance instance = start(Map.of("dossierId", "not-a-uuid"));

        assertThatThrownBy(() -> runJob(instance))
                .satisfies(failure -> assertFixedDossierUnavailable(failure, "not-a-uuid"));
        assertThat(storage.refs()).isEmpty();
        assertThat(managementService.createJobQuery().processInstanceId(instance.getId()).count()).isZero();
    }

    @Test
    void anUnknownDossierVariableIsAnIncidentWithTheFixedMessageAndWritesNothing() {
        deploy(false);
        UUID unknown = UUID.randomUUID();
        ProcessInstance instance = start(Map.of("dossierId", unknown.toString()));

        assertThatThrownBy(() -> runJob(instance))
                .satisfies(failure -> assertFixedDossierUnavailable(failure, unknown.toString()));
        assertThat(storage.refs()).isEmpty();
        assertThat(elements.findByDossierIdOrderByAddedAtAsc(unknown)).isEmpty();
        assertThat(managementService.createJobQuery().processInstanceId(instance.getId()).count()).isZero();
    }

    private static void assertFixedDossierUnavailable(Throwable failure, String forbidden) {
        assertThat(failure).isInstanceOf(FlowableException.class);
        StringBuilder messages = new StringBuilder();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current.getMessage() != null) {
                messages.append(current.getMessage()).append('\n');
            }
        }
        assertThat(messages.toString())
                .contains("call: overlay deposit failed: DOSSIER_UNAVAILABLE")
                .doesNotContain(forbidden);
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}

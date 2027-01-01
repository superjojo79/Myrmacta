package be.myrmacta.flavors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.connector.model.ConnectorInstanceData;
import be.myrmacta.domain.connector.port.in.ManageConnectorInstanceUseCase;
import be.myrmacta.domain.document.port.out.DocumentStoragePort;
import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.dossier.model.Dossier;
import be.myrmacta.domain.dossier.model.DossierElement;
import be.myrmacta.domain.dossier.model.DossierStatus;
import be.myrmacta.domain.dossier.model.DossierWorkflowLink;
import be.myrmacta.domain.dossier.model.ElementType;
import be.myrmacta.domain.dossier.port.in.UpdateDossierStatusUseCase;
import be.myrmacta.domain.dossier.port.out.DossierElementRepository;
import be.myrmacta.domain.dossier.port.out.DossierRepository;
import be.myrmacta.domain.dossier.port.out.DossierWorkflowLinkRepository;
import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.port.out.OverlayRuntimePort;
import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.ImportOutcome;
import be.myrmacta.domain.promotion.model.ImportPlan;
import be.myrmacta.domain.promotion.model.ImportReport;
import be.myrmacta.domain.promotion.model.OverlayRequirement;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.ReportEntry;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs;
import be.myrmacta.domain.promotion.port.in.ImportConfigurationUseCase;
import be.myrmacta.domain.promotion.port.out.UiValidator;
import be.myrmacta.domain.shared.PageQuery;
import be.myrmacta.domain.workflow.model.DraftArtifactType;
import be.myrmacta.domain.workflow.model.PendingDraft;
import be.myrmacta.domain.workflow.model.PublicationMode;
import be.myrmacta.domain.workflow.port.in.CompleteTaskUseCase;
import be.myrmacta.domain.workflow.port.in.ManageDraftsUseCase;
import be.myrmacta.application.workflow.ManualStartOrchestrator;
import be.myrmacta.infrastructure.config.TenantProperties;
import be.myrmacta.infrastructure.overlay.ChicoryOverlayRuntime;
import be.myrmacta.infrastructure.overlay.VerifiedOverlay;
import be.myrmacta.infrastructure.promotion.JsonArtifactCodec;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.flowable.engine.HistoryService;
import org.flowable.engine.ManagementService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.job.api.Job;
import org.flowable.task.api.Task;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.json.JsonMapper;

/**
 * Parcours rÃ©el de la flavor {@code demonstration-zip} : import des artefacts, publication DMN/BPMN, dÃ©marrage manuel,
 * connecteur DOCS et module wasm {@code zip-reader}, puis reprise des dÃ©pÃ´ts par l'overlay cÃ´tÃ© hÃ´te. Aucun mock du
 * runtime d'overlay ni du stockage : seul le validateur d'interface est remplacÃ©, comme dans {@link FlavorBundleImportIT}.
 */
@SpringBootTest(properties = "flowable.async-executor-activate=false")
@Import({OidcClientTestConfiguration.class, DemonstrationZipFlowIT.ZipFlowSupport.class})
class DemonstrationZipFlowIT {

    private static final Path FLAVORS = Path.of(System.getProperty("flavors.dir", "flavors"));
    private static final Path FLAVOR = FLAVORS.resolve("demonstration-zip");
    private static final String TENANT = "tenant_dev";
    private static final String PROCESS_KEY = "demonstrationZip";
    private static final AccessContext.User ADMIN = AccessContext.user("zip-flow-test", Set.of("TENANT_ADMIN"));
    private static final int MAX_IMPORT_RUNS = 4;
    private static final int MAX_JOBS = 20;
    private static final Pattern PARAMETER = Pattern.compile("\\{\\{([A-Za-z0-9_.-]{1,64})}}");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final List<String> STANDARD_LABELS = List.of(
            "metadata.json", "photo.png", "photo.jpg", "word/notice.docx", "docs/facture.pdf",
            "text/word/notice.docx.txt", "text/docs/facture.pdf.txt");

    /** Le runtime porte le vrai wasm versionnÃ©, avec le manifeste rÃ©el et la vÃ©rification SHA-256 de chargement. */
    @TestConfiguration(proxyBeanMethods = false)
    static class ZipFlowSupport {

        @Bean
        @Primary
        OverlayRuntimePort zipReaderRuntime() {
            byte[] wasm = resource("/overlay/zip-reader/zip-reader.wasm");
            Map<String, Object> manifest = json(resource("/overlay/zip-reader/overlay.json"));
            String expectedSha = manifest.get("wasmSha256").toString();
            String actualSha = sha256(wasm);
            if (!expectedSha.equals(actualSha)) {
                throw new IllegalStateException("zip-reader.wasm SHA-256 does not match overlay.json");
            }
            ChicoryOverlayRuntime runtime = new ChicoryOverlayRuntime(2, 1);
            runtime.load(new VerifiedOverlay(new OverlayManifest(
                    manifest.get("id").toString(),
                    manifest.get("version").toString(),
                    number(manifest.get("apiVersion")),
                    manifest.get("signer").toString(),
                    expectedSha,
                    manifest.get("description").toString(),
                    limits(manifest)), wasm));
            return runtime;
        }

        @Bean
        @Primary
        RecordingStorage zipFlowStorage(
                @Qualifier("filesystemDocumentStoragePort") DocumentStoragePort delegate) {
            return new RecordingStorage(delegate);
        }
    }

    /** Le vrai stockage de fichiers, observÃ© sans Ãªtre remplacÃ© : rÃ©fÃ©rences Ã©crites et suppressions effectives. */
    static final class RecordingStorage implements DocumentStoragePort {

        private final DocumentStoragePort delegate;
        private final List<String> written = new CopyOnWriteArrayList<>();
        private final List<String> observedWrites = new CopyOnWriteArrayList<>();
        private final List<String> observedDeletes = new CopyOnWriteArrayList<>();

        RecordingStorage(DocumentStoragePort delegate) {
            this.delegate = delegate;
        }

        @Override
        public String store(String tenantId, String contentType, byte[] content) {
            String ref = delegate.store(tenantId, contentType, content);
            written.add(ref);
            observedWrites.add(ref);
            return ref;
        }

        @Override
        public byte[] retrieve(String tenantId, String storageRef) {
            return delegate.retrieve(tenantId, storageRef);
        }

        @Override
        public boolean exists(String tenantId, String storageRef) {
            return delegate.exists(tenantId, storageRef);
        }

        @Override
        public void delete(String tenantId, String storageRef) {
            delegate.delete(tenantId, storageRef);
            observedDeletes.add(storageRef);
        }

        List<String> observedWrites() {
            return List.copyOf(observedWrites);
        }

        List<String> observedDeletes() {
            return List.copyOf(observedDeletes);
        }

        void clearObservations() {
            observedWrites.clear();
            observedDeletes.clear();
        }

        void cleanup() {
            for (String ref : written) {
                if (delegate.exists(TENANT, ref)) {
                    delegate.delete(TENANT, ref);
                }
            }
            written.clear();
            clearObservations();
        }
    }

    /** Seul le validateur d'interface est hors sujet : son moteur appartient Ã  l'exploitation. */
    @MockitoBean private UiValidator uiValidator;

    @Autowired private ImportConfigurationUseCase importer;
    @Autowired private ManageDraftsUseCase drafts;
    @Autowired private ManageConnectorInstanceUseCase connectors;
    @Autowired private ManualStartOrchestrator starter;
    @Autowired private UpdateDossierStatusUseCase dossierStatuses;
    @Autowired private CompleteTaskUseCase completeTask;
    @Autowired private DossierRepository dossiers;
    @Autowired private DossierWorkflowLinkRepository workflowLinks;
    @Autowired private DossierElementRepository elements;
    @Autowired private OverlayRuntimePort overlays;
    @Autowired private RecordingStorage storage;
    @Autowired private TenantProperties tenantProperties;
    @Autowired private RuntimeService runtimeService;
    @Autowired private TaskService taskService;
    @Autowired private ManagementService managementService;
    @Autowired private HistoryService historyService;

    @BeforeEach
    void uiIsValidAndObservationsAreEmpty() {
        when(uiValidator.available()).thenReturn(true);
        when(uiValidator.validate(any())).thenReturn(UiValidator.Result.valid(List.of()));
        storage.clearObservations();
    }

    @AfterEach
    void deleteStoredObjects() {
        storage.cleanup();
    }

    @Test
    void demonstrationZipRunsFromImportedArtifactsThroughTheRealWasmAndDocsConnector() throws Exception {
        OverlayManifest installed = overlays.manifest("zip-reader").orElseThrow();
        assertThat(installed.version()).isEqualTo("1.0.0");
        assertThat(installed.wasmSha256())
                .isEqualTo(sha256(resource("/overlay/zip-reader/zip-reader.wasm")))
                .isEqualTo("96df1e6a25d022f9ddde573668451089b9731ef4e83f16f4e47306c131c722d4");
        assertThat(installed.limits()).isEqualTo(new OverlayLimits(
                2_048, 5_000, 12 * 1024 * 1024, 512, 40L * 1024 * 1024, 64 * 1024));
        assertThat(overlays.installed()).extracting(OverlayManifest::id).contains("zip-reader");

        importFlavor();
        enableDocs();
        publishBpmnDraft();

        Scenario standard = runScenario("ZIP-DEMO-001", "STANDARD", "lot-standard.base64.txt");

        assertThat(standard.link().status()).isEqualTo("EXTRAIT");
        assertThat(standard.link().endReason()).isEqualTo("COMPLETED");
        assertThat(standard.link().endedAt()).isNotNull();
        assertThat(standard.circuit()).isEqualTo("STANDARD");
        assertThat(standard.extractionOk()).isTrue();
        assertThat(standard.extractionJson().get("ok").asBoolean()).isTrue();
        assertThat(standard.extractionJson().get("parts")).hasSize(5);
        assertThat(standard.extractionJson().get("text")).hasSize(2);
        assertThat(standard.extractionJson().get("parts").findValuesAsString("name"))
                .containsExactly("metadata.json", "photo.png", "photo.jpg", "word/notice.docx", "docs/facture.pdf");
        assertThat(standard.extractionJson().get("text").findValuesAsString("name"))
                .containsExactly("text/word/notice.docx.txt", "text/docs/facture.pdf.txt");
        assertThat(standard.archiveRef()).isNotBlank();
        assertThat(standard.storageWrites()).contains(standard.archiveRef());
        assertThat(standard.storageDeletes()).contains(standard.archiveRef());
        assertThat(storage.exists(tenantProperties.id(), standard.archiveRef()))
                .as("l'archive temporaire est supprimÃ©e aprÃ¨s extraction")
                .isFalse();

        List<DossierElement> pieces = standard.elements();
        assertThat(pieces).extracting(DossierElement::label).containsExactlyInAnyOrderElementsOf(STANDARD_LABELS);
        assertThat(pieces).extracting(DossierElement::storageRef).doesNotHaveDuplicates();
        assertThat(pieces).allSatisfy(piece -> {
            assertThat(piece.type()).isEqualTo(ElementType.ATTACHMENT);
            assertThat(piece.addedBy()).isEqualTo("system");
            assertThat(piece.workflowStepId()).isEqualTo("extractionZip");
            assertThat(piece.storageRef()).startsWith(tenantProperties.id() + "/");
            assertThat(piece.metadata())
                    .containsEntry("overlayId", "zip-reader")
                    .containsEntry("overlayActivity", "extractionZip")
                    .containsEntry("overlayDeposit", piece.label())
                    .doesNotContainKey("pieceKey");
            byte[] content = storage.retrieve(tenantProperties.id(), piece.storageRef());
            assertThat(((Number) piece.metadata().get("sizeBytes")).longValue()).isEqualTo(content.length);
            assertThat(piece.metadata().get("sha256")).isEqualTo(sha256(content));
            assertThat(storage.exists(tenantProperties.id(), piece.storageRef())).isTrue();
        });
        assertThat(pieces).noneMatch(piece -> piece.type() == ElementType.PRODUCED_DOC);

        Map<String, DossierElement> byLabel = new LinkedHashMap<>();
        for (DossierElement piece : pieces) {
            byLabel.put(piece.label(), piece);
        }
        assertMetadata(byLabel.get("metadata.json"), "metadata.json", "application/json");
        assertMetadata(byLabel.get("photo.png"), "photo.png", "image/png");
        assertMetadata(byLabel.get("photo.jpg"), "photo.jpg", "image/jpeg");
        assertMetadata(byLabel.get("word/notice.docx"), "notice.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        assertMetadata(byLabel.get("docs/facture.pdf"), "facture.pdf", "application/pdf");
        assertMetadata(byLabel.get("text/word/notice.docx.txt"), "notice.docx.txt", "text/plain");
        assertMetadata(byLabel.get("text/docs/facture.pdf.txt"), "facture.pdf.txt", "text/plain");
        assertThat(content(byLabel.get("text/word/notice.docx.txt"))).contains("Bonjour ZIP");
        assertThat(content(byLabel.get("text/docs/facture.pdf.txt"))).contains("Facture 2026");
        assertThat(json(content(byLabel.get("metadata.json")).getBytes(StandardCharsets.UTF_8))).isNotEmpty();
        assertThat(storage.observedWrites()).containsAll(byLabel.values().stream()
                .map(DossierElement::storageRef).toList());

        storage.clearObservations();
        Scenario sensitive = runScenario("ZIP-DEMO-002", "SENSIBLE", "lot-standard.base64.txt");
        assertThat(sensitive.extractionOk()).isTrue();
        assertThat(sensitive.circuit()).isEqualTo("REVUE");
        assertThat(sensitive.link().status()).isEqualTo("A_VERIFIER");
        assertThat(sensitive.elements()).hasSize(7);

        storage.clearObservations();
        Scenario trap = runScenario("ZIP-DEMO-003", "STANDARD", "lot-piege.base64.txt");

        assertThat(trap.extractionOk()).isFalse();
        assertThat(trap.extractionJson().get("ok").asBoolean()).isFalse();
        assertThat(trap.extractionJson().get("code").asString()).isEqualTo("ZIP_SLIP");
        assertThat(trap.elements()).isEmpty();
        assertThat(trap.storageDeletes()).doesNotContain(trap.archiveRef());
        assertThat(storage.exists(tenantProperties.id(), trap.archiveRef()))
                .as("l'archive refusÃ©e est conservÃ©e pour analyse")
                .isTrue();
        assertThat(trap.link().status()).isEqualTo("REFUS_EXTRACTION");
        assertThat(trap.link().endReason()).isEqualTo("CANCELLED");
        assertThat(trap.link().endedAt()).isNotNull();
        assertThat(dossiers.findById(standard.dossierId()).orElseThrow().status()).isEqualTo(DossierStatus.EN_COURS);
        assertThat(dossiers.findById(trap.dossierId()).orElseThrow().status()).isEqualTo(DossierStatus.EN_COURS);
    }

    private Scenario runScenario(String reference, String typeLot, String payloadFile) throws Exception {
        Dossier draft = dossiers.save(new Dossier(
                UUID.randomUUID(), TENANT, reference, "ZIP_DEMO", "DÃ©monstration " + reference,
                DossierStatus.DRAFT,
                Map.of("referenceLot", reference, "typeLot", typeLot),
                null, 0, "zip-flow-test", Instant.now(), null, null, null, null, null));
        Dossier opened = dossierStatuses.update(new UpdateDossierStatusUseCase.UpdateDossierStatusCommand(
                draft.id(), DossierStatus.OUVERT, "zip-flow-test", draft.version()), ADMIN);
        assertThat(opened.status()).isEqualTo(DossierStatus.OUVERT);

        String zipBase64 = Files.readString(FLAVOR.resolve("demo").resolve(payloadFile), StandardCharsets.UTF_8).trim();
        ManualStartOrchestrator.StartResult started = starter.start(
                opened.id(), PROCESS_KEY, Map.of("zipBase64", zipBase64),
                "zip-flow-" + reference + "-" + UUID.randomUUID(), "zip-flow-test");
        assertThat(started.replay()).isFalse();
        DossierWorkflowLink link = started.link();
        String processInstanceId = link.processInstanceId();
        assertThat(processInstanceId).isNotBlank();
        assertThat(dossiers.findById(opened.id()).orElseThrow().status()).isEqualTo(DossierStatus.EN_COURS);

        Task depot = taskService.createTaskQuery().processInstanceId(processInstanceId)
                .taskDefinitionKey("utDepot").singleResult();
        assertThat(depot).isNotNull();
        completeTask.complete(depot.getId(), opened.id().toString(), Map.of(), ADMIN);
        runJobs(processInstanceId);

        assertThat(runtimeService.createProcessInstanceQuery().processInstanceId(processInstanceId).count()).isZero();
        assertThat(managementService.createJobQuery().processInstanceId(processInstanceId).count()).isZero();
        DossierWorkflowLink finished = workflowLinks.findById(link.id()).orElseThrow();
        return new Scenario(
                opened.id(), finished,
                (String) history(processInstanceId, "extraction"),
                Boolean.TRUE.equals(history(processInstanceId, "extractionOk")),
                (String) history(processInstanceId, "circuit"),
                (String) history(processInstanceId, "zipStorageRef"),
                elements.findByDossierIdOrderByAddedAtAsc(opened.id()),
                storage.observedWrites(), storage.observedDeletes());
    }

    private void runJobs(String processInstanceId) {
        for (int i = 0; i < MAX_JOBS; i++) {
            List<Job> jobs = managementService.createJobQuery().processInstanceId(processInstanceId).list();
            if (jobs.isEmpty()) {
                return;
            }
            for (Job job : jobs) {
                managementService.executeJob(job.getId());
            }
        }
        throw new AssertionError("les jobs Flowable n'ont pas convergÃ© pour " + processInstanceId);
    }

    private Object history(String processInstanceId, String name) {
        var variable = historyService.createHistoricVariableInstanceQuery()
                .processInstanceId(processInstanceId).variableName(name).singleResult();
        return variable == null ? null : variable.getValue();
    }

    private void assertMetadata(DossierElement piece, String filename, String contentType) {
        assertThat(piece).isNotNull();
        assertThat(piece.metadata())
                .containsEntry("filename", filename)
                .containsEntry("contentType", contentType);
    }

    private String content(DossierElement piece) {
        return new String(storage.retrieve(tenantProperties.id(), piece.storageRef()), StandardCharsets.UTF_8);
    }

    private void importFlavor() throws IOException {
        ConfigurationBundle bundle = load(FLAVOR);
        Map<String, String> parameters = parametersOf(bundle);
        Map<String, Map<String, String>> secrets = secretsOf(FLAVOR);
        ImportReport report = null;
        int run = 0;
        do {
            run++;
            report = importer.apply(ADMIN, bundle, secrets, parameters, bundle.sha256(),
                    ImportConfigurationUseCase.Channel.ADMIN);
            assertThat(report.entries()).as("import run %s", run)
                    .noneMatch(entry -> entry.outcome() == ImportOutcome.FAILED)
                    .noneMatch(entry -> entry.outcome() == ImportOutcome.SKIPPED && !waitsForAnotherRun(entry));
            publishDmnDrafts();
        } while (run < MAX_IMPORT_RUNS
                && report.entries().stream().anyMatch(entry -> entry.outcome() == ImportOutcome.SKIPPED));
        assertThat(report.entries()).as("dernier passage d'import")
                .allMatch(entry -> entry.outcome() == ImportOutcome.APPLIED
                        || entry.outcome() == ImportOutcome.UNCHANGED);
        assertThat(unexpected(importer.plan(ADMIN, bundle, parameters))).isEmpty();
    }

    /** Geste manuel de la flavor : un connecteur importÃ© naÃ®t dÃ©sactivÃ©, DOCS doit Ãªtre actif pour la publication et les jobs. */
    private void enableDocs() {
        ConnectorInstanceData docs = connectors.list(TENANT, PageQuery.of(0, 100), ADMIN).content().stream()
                .filter(connector -> connector.name().equals("DOCS")
                        && connector.connectorType().equals("document-storage"))
                .findFirst().orElseThrow(() -> new AssertionError("connecteur DOCS absent aprÃ¨s import"));
        ConnectorInstanceData enabled = connectors.update(new ManageConnectorInstanceUseCase.UpdateCommand(
                docs.id(), TENANT, docs.name(), true, docs.config(), false), ADMIN);
        assertThat(enabled.enabled()).isTrue();
    }

    private void publishDmnDrafts() {
        for (PendingDraft draft : drafts.listPending(ADMIN)) {
            if (draft.type() == DraftArtifactType.DMN) {
                drafts.publish(ADMIN, DraftArtifactType.DMN, draft.key(), draft.updatedAt(), PublicationMode.MANUAL);
            }
        }
    }

    private void publishBpmnDraft() {
        PendingDraft bpmn = drafts.listPending(ADMIN).stream()
                .filter(draft -> draft.type() == DraftArtifactType.BPMN && draft.key().equals(PROCESS_KEY))
                .findFirst().orElseThrow(() -> new AssertionError("brouillon BPMN demonstrationZip absent"));
        drafts.publish(ADMIN, DraftArtifactType.BPMN, bpmn.key(), bpmn.updatedAt(), PublicationMode.MANUAL);
        assertThat(drafts.listPending(ADMIN)).noneMatch(draft ->
                draft.type() == DraftArtifactType.BPMN && draft.key().equals(PROCESS_KEY));
    }

    private static boolean waitsForAnotherRun(ReportEntry entry) {
        return (entry.type() == ArtifactType.BPMN || entry.type() == ArtifactType.WORKFLOW_CONFIG)
                && (entry.message().contains("which this import creates")
                        || entry.message().contains("its BPMN process is blocked")
                        || entry.message().contains("which is only a draft"));
    }

    private static List<String> unexpected(ImportPlan plan) {
        List<String> problems = new ArrayList<>();
        plan.entries().forEach(entry -> {
            if (entry.action() == PlanAction.BLOCKED || entry.action() == PlanAction.CONFLICT) {
                problems.add(entry.type() + " " + entry.key() + " " + entry.action() + ": " + entry.reason());
            }
        });
        return problems;
    }

    /** Copie volontaire du chargement de {@link FlavorBundleImportIT} : la flavor est lue telle quelle sur le disque. */
    private static ConfigurationBundle load(Path flavor) throws IOException {
        List<BundleEntry> entries = new ArrayList<>();
        for (ArtifactType type : ArtifactType.values()) {
            Path dir = flavor.resolve("bundle").resolve(type.directory());
            if (!Files.isDirectory(dir)) {
                continue;
            }
            if (type == ArtifactType.UI_APP) {
                loadUiApps(dir, entries);
                continue;
            }
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : files.sorted().toList()) {
                    String name = file.getFileName().toString();
                    assertThat(name).as("file name of %s", file).endsWith(type.extension());
                    entries.add(new BundleEntry(type, name.substring(0, name.length() - type.extension().length()),
                            Files.readAllBytes(file)));
                }
            }
        }
        List<OverlayRequirement> overlays = requiredOverlays(manifest(flavor));
        return new ConfigurationBundle(overlays.isEmpty() ? ConfigurationBundle.FORMAT_VERSION
                        : OverlayRequirement.SINCE_FORMAT,
                Instant.parse("2026-12-04T10:00:00Z"), flavor.getFileName().toString(), "", entries, overlays);
    }

    private static void loadUiApps(Path uiDir, List<BundleEntry> entries) throws IOException {
        List<Path> apps;
        try (Stream<Path> children = Files.list(uiDir)) {
            apps = children.filter(Files::isDirectory).sorted().toList();
        }
        for (Path app : apps) {
            Map<String, String> files = new TreeMap<>();
            try (Stream<Path> paths = Files.walk(app)) {
                for (Path file : paths.filter(Files::isRegularFile).sorted().toList()) {
                    String relative = app.relativize(file).toString().replace('\\', '/');
                    files.put(relative, Files.readString(file, StandardCharsets.UTF_8));
                }
            }
            entries.add(new BundleEntry(ArtifactType.UI_APP, app.getFileName().toString(),
                    new JsonArtifactCodec().encode(new ConfigDocs.UiAppDoc(files))));
        }
    }

    @SuppressWarnings("unchecked")
    private static List<OverlayRequirement> requiredOverlays(Map<String, Object> manifest) {
        Map<String, Object> requires = (Map<String, Object>) manifest.getOrDefault("requires", Map.of());
        List<OverlayRequirement> result = new ArrayList<>();
        for (Map<String, Object> overlay : (List<Map<String, Object>>) requires.getOrDefault("overlays", List.of())) {
            result.add(new OverlayRequirement(overlay.get("id").toString(), overlay.get("version").toString()));
        }
        return result;
    }

    private static Map<String, String> parametersOf(ConfigurationBundle bundle) {
        Map<String, String> values = new TreeMap<>();
        for (BundleEntry entry : bundle.entries()) {
            Matcher matcher = PARAMETER.matcher(new String(entry.content(), StandardCharsets.UTF_8));
            while (matcher.find()) {
                String name = matcher.group(1);
                values.put(name, name.endsWith("URL")
                        ? "https://" + name.toLowerCase().replace('_', '-') + ".example.com/api"
                        : name.endsWith("HOSTS")
                                ? name.toLowerCase().replace('_', '-') + ".example.com"
                                : "value-" + name.toLowerCase());
            }
        }
        return values;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, String>> secretsOf(Path flavor) throws IOException {
        Map<String, Map<String, String>> secrets = new TreeMap<>();
        Map<String, Object> prerequisites = (Map<String, Object>) manifest(flavor)
                .getOrDefault("prerequisites", Map.of());
        for (Map<String, Object> connector : (List<Map<String, Object>>) prerequisites
                .getOrDefault("connectors", List.of())) {
            Map<String, String> values = new TreeMap<>();
            for (Object field : (List<Object>) connector.getOrDefault("secrets", List.of())) {
                values.put(field.toString(), "test-only-" + field);
            }
            secrets.put(connector.get("key").toString(), values);
        }
        return secrets;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> manifest(Path flavor) throws IOException {
        return new Yaml().load(Files.readString(flavor.resolve("flavor.yaml")));
    }

    private record Scenario(
            UUID dossierId,
            DossierWorkflowLink link,
            String extraction,
            boolean extractionOk,
            String circuit,
            String archiveRef,
            List<DossierElement> elements,
            List<String> storageWrites,
            List<String> storageDeletes) {

        tools.jackson.databind.JsonNode extractionJson() {
            return JSON.readTree(extraction);
        }
    }

    @SuppressWarnings("unchecked")
    private static OverlayLimits limits(Map<String, Object> manifest) {
        Map<String, Object> values = (Map<String, Object>) manifest.get("limits");
        return new OverlayLimits(
                number(values.get("memoryPages")),
                ((Number) values.get("timeoutMillis")).longValue(),
                number(values.get("maxInputBytes")),
                number(values.get("maxDeposits")),
                ((Number) values.get("maxDepositBytes")).longValue(),
                number(values.get("maxResultBytes")));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(byte[] bytes) {
        return JSON.readValue(bytes, Map.class);
    }

    private static int number(Object value) {
        return ((Number) value).intValue();
    }

    private static byte[] resource(String name) {
        try (InputStream input = DemonstrationZipFlowIT.class.getResourceAsStream(name)) {
            if (input == null) {
                throw new IllegalStateException("Ressource absente : " + name);
            }
            return input.readAllBytes();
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
package be.myrmacta.flavors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import be.myrmacta.domain.dossier.model.AccessContext;
import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.promotion.model.ArtifactType;
import be.myrmacta.domain.promotion.model.BundleEntry;
import be.myrmacta.domain.promotion.model.ConfigurationBundle;
import be.myrmacta.domain.promotion.model.ImportOutcome;
import be.myrmacta.domain.promotion.model.ImportPlan;
import be.myrmacta.domain.promotion.model.ImportReport;
import be.myrmacta.domain.promotion.model.OverlayRequirement;
import be.myrmacta.domain.promotion.model.OverlayRequirementException;
import be.myrmacta.domain.promotion.model.ReportEntry;
import be.myrmacta.domain.promotion.model.PlanAction;
import be.myrmacta.domain.promotion.model.doc.ConfigDocs;
import be.myrmacta.domain.promotion.port.in.ImportConfigurationUseCase;
import be.myrmacta.domain.promotion.port.out.UiValidator;
import be.myrmacta.domain.workflow.model.DraftArtifactType;
import be.myrmacta.domain.workflow.model.PendingDraft;
import be.myrmacta.domain.workflow.model.PublicationMode;
import be.myrmacta.domain.workflow.model.StartVariableDeclaration;
import be.myrmacta.domain.workflow.port.in.ManageDraftsUseCase;
import be.myrmacta.domain.workflow.port.out.BpmnParserPort;
import be.myrmacta.infrastructure.overlay.ChicoryOverlayRuntime;
import be.myrmacta.infrastructure.promotion.JsonArtifactCodec;
import be.myrmacta.support.OidcClientTestConfiguration;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.yaml.snakeyaml.Yaml;

/**
 * §159 — chaque flavor de {@code flavors/} est un MVP importable : son manifeste est cohérent avec son dossier, et son bundle passe l'import
 * <b>à blanc</b> sur la vraie application (validateurs BPMN, schémas, connecteurs) : aucun artefact en conflit, aucun bloqué hors
 * dépendance de seconde passe. Les artefacts qui attendent un autre passage (connecteur, gabarit, DMN en brouillon publiée entre deux passages) sont les seuls cas admis ; au dernier passage plus rien n'est bloqué. Cela applique la règle « une flavor
 * {@code mvp} est importable » ; le parcours métier de bout en bout se joue avec {@code demo/recipe.md}.
 */
@SpringBootTest(properties = "flowable.async-executor-activate=false")
@Import(OidcClientTestConfiguration.class)
class FlavorBundleImportIT {

    private static final Path FLAVORS = Path.of(System.getProperty("flavors.dir", "flavors"));
    private static final AccessContext.User ADMIN = AccessContext.user("flavor-import-test", Set.of("TENANT_ADMIN"));
    private static final int MAX_RUNS = 4;
    private static final Pattern PARAMETER = Pattern.compile("\\{\\{([A-Za-z0-9_.-]{1,64})}}");
    private static final OverlayManifest ZIP_READER = new OverlayManifest(
            "zip-reader", "1.0.0", 1, "flavor-test", "0".repeat(64),
            "Extraction ZIP de démonstration",
            new OverlayLimits(2_048, 5_000, 12 * 1024 * 1024, 512, 40L * 1024 * 1024, 64 * 1024));

    /** Les hôtes de l'exemple n'existent pas : la garde SSRF résout le DNS, ce que ce test n'a pas à faire. */
    @MockitoBean private be.myrmacta.infrastructure.notification.OutboundUrlGuard outboundUrlGuard;

    /** Seul zip-reader est installé : les autres exigences doivent rester refusées avant toute écriture. */
    @MockitoBean private ChicoryOverlayRuntime overlayRuntime;

    /** Le validateur d'interface est un composant d'exploitation : le test fournit son contrat, pas son moteur. */
    @MockitoBean private UiValidator uiValidator;

    @Autowired private ImportConfigurationUseCase importer;
    @Autowired private ManageDraftsUseCase drafts;
    @Autowired private BpmnParserPort bpmnParser;

    @BeforeEach
    void installPrerequisites() {
        when(overlayRuntime.manifest(anyString())).thenReturn(Optional.empty());
        when(overlayRuntime.manifest("zip-reader")).thenReturn(Optional.of(ZIP_READER));
        when(overlayRuntime.installed()).thenReturn(List.of(ZIP_READER));
        when(uiValidator.available()).thenReturn(true);
        when(uiValidator.validate(any())).thenReturn(UiValidator.Result.valid(List.of()));
    }

    @Test
    void everyFlavorHasACoherentManifest() throws IOException {
        for (Path flavor : flavors()) {
            Map<String, Object> manifest = manifest(flavor);
            String dir = flavor.getFileName().toString();
            assertThat(manifest).as(dir).containsKeys("id", "name", "version", "bundle-format", "maturity", "requires", "manual-steps", "recipe");
            assertThat(manifest.get("id")).as(dir).isEqualTo(dir);
            // §163 (D-OVERLAY-REQUIRES) : une flavor qui requiert des overlays est un bundle de format 5, les autres restent en 3
            assertThat(manifest.get("bundle-format")).as(dir)
                    .isEqualTo(requiredOverlays(manifest).isEmpty() ? ConfigurationBundle.FORMAT_VERSION : OverlayRequirement.SINCE_FORMAT);
            assertThat(manifest.get("maturity").toString()).as(dir).isIn("mvp", "example");
            assertThat((List<?>) manifest.get("manual-steps")).as("manual-steps of %s", dir).isNotEmpty();
            assertThat(flavor.resolve(manifest.get("recipe").toString())).as("recipe of %s", dir).exists();
            assertThat(flavor.resolve("SPEC.md")).as(dir).exists();
            assertThat(flavor.resolve("README.md")).as(dir).exists();
            // aucun secret : aucun connecteur du bundle ne porte la valeur d'un champ qu'il déclare secret (secretFields), ni l'un des champs secrets connus
            assertNoSecretValues(flavor);
        }
    }

    @Test
    void demonstrationZip_declaresTheBase64PayloadAsARequiredStartVariable() throws IOException {
        Path bpmn = FLAVORS.resolve("demonstration-zip/bundle/bpmn/demonstrationZip.bpmn20.xml");
        assertThat(bpmnParser.extractStartVariables(Files.readAllBytes(bpmn), "demonstrationZip"))
                .containsExactly(new StartVariableDeclaration("zipBase64", "Contenu base64 du ZIP", true));
    }

    @Test
    void everyFlavorBundleImportsOnTheRealApplicationAndThenPlansCleanly() throws IOException {
        for (Path flavor : flavors()) {
            ConfigurationBundle bundle = load(flavor);
            Map<String, String> parameters = parametersOf(bundle);
            Map<String, Map<String, String>> secrets = secretsOf(flavor);

            // Passages successifs : le BPMN attend le connecteur, le gabarit ou la DMN créés par l'import précédent ; une DMN
            // arrive en brouillon et se publie (geste humain) entre deux passages. Au plus MAX_RUNS passages.
            ImportReport report = null;
            int run = 0;
            do {
                run++;
                report = importer.apply(ADMIN, bundle, secrets, parameters, bundle.sha256(), ImportConfigurationUseCase.Channel.ADMIN);
                assertThat(report.entries()).as("run %s of %s", run, flavor)
                        .noneMatch(e -> e.outcome() == ImportOutcome.FAILED)
                        .noneMatch(e -> e.outcome() == ImportOutcome.SKIPPED && !waitsForAnotherRun(e));
                publishDmnDrafts();
            } while (run < MAX_RUNS && report.entries().stream().anyMatch(e -> e.outcome() == ImportOutcome.SKIPPED));

            // Aucun artefact ne reste bloqué hors cas déclarés : le dernier passage applique ou laisse inchangé, sans exception
            assertThat(report.entries()).as("last run (%s) of %s: %s", run, flavor, report.entries())
                    .allMatch(e -> e.outcome() == ImportOutcome.APPLIED || e.outcome() == ImportOutcome.UNCHANGED);

            assertThat(unexpected(importer.plan(ADMIN, bundle, parameters))).as("plan after the import of %s", flavor).isEmpty();
        }
    }

    /**
     * §163 (D-OVERLAY-REQUIRES) sur l'application réelle : un bundle qui exige un overlay réellement absent est refusé net au
     * plan comme à l'application, et rien n'est écrit. Le runtime de test installe zip-reader pour les flavors, pas cet identifiant.
     */
    @Test
    void aBundleRequiringAnOverlayThisInstanceLacksIsRefusedBeforeAnyWrite() throws IOException {
        ConfigurationBundle base = load(flavors().getFirst());
        ConfigurationBundle bundle = new ConfigurationBundle(OverlayRequirement.SINCE_FORMAT, base.generatedAt(), base.sourceLabel(), "",
                base.entries(), List.of(new OverlayRequirement("absent-overlay", ">=1.0.0")));
        assertThatThrownBy(() -> importer.plan(ADMIN, bundle, parametersOf(bundle)))
                .isInstanceOf(OverlayRequirementException.class).hasMessageContaining("'absent-overlay'");
        assertThatThrownBy(() -> importer.apply(ADMIN, bundle, Map.of(), parametersOf(bundle), bundle.sha256(),
                ImportConfigurationUseCase.Channel.ADMIN)).isInstanceOf(OverlayRequirementException.class);
    }

    /** Un humain publie les brouillons de DMN que l'import vient de déposer ; le BPMN reste un brouillon à relire. */
    private void publishDmnDrafts() {
        for (PendingDraft draft : drafts.listPending(ADMIN)) {
            if (draft.type() == DraftArtifactType.DMN) {
                drafts.publish(ADMIN, DraftArtifactType.DMN, draft.key(), draft.updatedAt(), PublicationMode.MANUAL);
            }
        }
    }

    private static boolean waitsForAnotherRun(ReportEntry e) {
        return (e.type() == ArtifactType.BPMN || e.type() == ArtifactType.WORKFLOW_CONFIG)
                && (e.message().contains("which this import creates") || e.message().contains("its BPMN process is blocked")
                        || e.message().contains("which is only a draft"));
    }

    /** Une valeur factice par champ secret déclaré au manifeste : à l'installation, c'est l'humain qui les saisit. */
    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, String>> secretsOf(Path flavor) throws IOException {
        Map<String, Map<String, String>> secrets = new TreeMap<>();
        Map<String, Object> prerequisites = (Map<String, Object>) manifest(flavor).getOrDefault("prerequisites", Map.of());
        for (Map<String, Object> connector : (List<Map<String, Object>>) prerequisites.getOrDefault("connectors", List.of())) {
            Map<String, String> values = new TreeMap<>();
            for (Object field : (List<Object>) connector.getOrDefault("secrets", List.of())) {
                // customHeaders (et tout champ JSON) doit être un JSON valide, sinon le connecteur est refusé à l'enregistrement
                values.put(field.toString(), "customHeaders".equals(field.toString()) ? "{}" : "test-only-" + field);
            }
            secrets.put(connector.get("key").toString(), values);
        }
        return secrets;
    }

    /** Artefacts bloqués ou en conflit dans un plan. */
    private static List<String> unexpected(ImportPlan plan) {
        List<String> problems = new ArrayList<>();
        plan.entries().forEach(e -> {
            if (e.action() == PlanAction.BLOCKED || e.action() == PlanAction.CONFLICT) {
                problems.add(e.type() + " " + e.key() + " " + e.action() + ": " + e.reason());
            }
        });
        return problems;
    }

    private static List<Path> flavors() throws IOException {
        try (Stream<Path> dirs = Files.list(FLAVORS)) {
            return dirs.filter(d -> Files.exists(d.resolve("flavor.yaml"))).sorted().toList();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> manifest(Path flavor) throws IOException {
        return new Yaml().load(Files.readString(flavor.resolve("flavor.yaml")));
    }

    private static final Set<String> SECRET_KEYS =
            Set.of("authHeaderValue", "basicPassword", "oauthClientSecret", "customHeaders", "password", "privateKey");

    @SuppressWarnings("unchecked")
    private static void assertNoSecretValues(Path flavor) throws IOException {
        Path dir = flavor.resolve("bundle/connectors");
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.sorted().toList()) {
                Map<String, Object> connector = tools.jackson.databind.json.JsonMapper.builder().build().readValue(file.toFile(), Map.class);
                Map<String, Object> config = (Map<String, Object>) connector.getOrDefault("config", Map.of());
                assertThat(config.keySet()).as("config of %s carries no secret value", file).doesNotContainAnyElementsOf(SECRET_KEYS);
                List<String> declared = (List<String>) connector.getOrDefault("secretFields", List.of());
                if (!declared.isEmpty()) {
                    assertThat(config.keySet()).as("config of %s holds none of its declared secretFields", file)
                            .doesNotContainAnyElementsOf(declared);
                }
            }
        }
    }

    /** Le dossier {@code bundle/} lu comme un bundle : type par répertoire, clé = nom de fichier sans extension. */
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
        return new ConfigurationBundle(overlays.isEmpty() ? ConfigurationBundle.FORMAT_VERSION : OverlayRequirement.SINCE_FORMAT,
                Instant.parse("2026-12-04T10:00:00Z"), flavor.getFileName().toString(), "", entries, overlays);
    }

    /** Une interface est un dossier {@code ui/<id>/}, pas un fichier plat : son contenu devient un UiAppDoc. */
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
            assertThat(files).as("interface %s", app).containsKey("app.yaml");
            entries.add(new BundleEntry(ArtifactType.UI_APP, app.getFileName().toString(),
                    new JsonArtifactCodec().encode(new ConfigDocs.UiAppDoc(files))));
        }
    }

    /** {@code requires.overlays} du manifeste : {@code [{id, version}]}. */
    @SuppressWarnings("unchecked")
    private static List<OverlayRequirement> requiredOverlays(Map<String, Object> manifest) {
        Map<String, Object> requires = (Map<String, Object>) manifest.getOrDefault("requires", Map.of());
        List<OverlayRequirement> result = new ArrayList<>();
        for (Map<String, Object> o : (List<Map<String, Object>>) requires.getOrDefault("overlays", List.of())) {
            result.add(new OverlayRequirement(o.get("id").toString(), o.get("version").toString()));
        }
        return result;
    }

    /** Une valeur plausible par paramètre rencontré (le vrai jeu de valeurs est celui de l'environnement cible). */
    private static Map<String, String> parametersOf(ConfigurationBundle bundle) {
        Map<String, String> values = new TreeMap<>();
        for (BundleEntry e : bundle.entries()) {
            Matcher m = PARAMETER.matcher(new String(e.content(), StandardCharsets.UTF_8));
            while (m.find()) {
                String name = m.group(1);
                values.put(name, name.endsWith("URL") ? "https://" + name.toLowerCase().replace('_', '-') + ".example.com/api"
                        : name.endsWith("HOSTS") ? name.toLowerCase().replace('_', '-') + ".example.com"
                        : "value-" + name.toLowerCase());
            }
        }
        return values;
    }
}
